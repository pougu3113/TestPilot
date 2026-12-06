import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, stream } from './api'

const builtin = { id: 'builtin', name: 'InstantGo', openApi: null, filename: '内置 OpenAPI', revision: 'builtin' }
const projectKey = 'testpilot-projects-v1'
const runKey = 'testpilot-runs-v1'

function load(key, fallback) {
  try { return JSON.parse(localStorage.getItem(key)) || fallback } catch { return fallback }
}

function save(key, data) {
  try { localStorage.setItem(key, JSON.stringify(data)) } catch { ElMessage.warning('浏览器存储空间不足') }
}

export function useWorkspace() {
  const projects = ref(load(projectKey, [builtin]))
  const projectId = ref(projects.value[0]?.id || builtin.id)
  const project = computed(() => projects.value.find(item => item.id === projectId.value) || builtin)
  const inspection = ref(null)
  const connected = ref(false)
  const inspectBusy = ref(false)
  const history = ref([])
  const historyBusy = ref(false)
  const runDrafts = ref(load(runKey, {}))
  const run = ref(null)
  const plan = ref(null)
  const planInput = ref(null)
  const trace = ref([])
  const busy = ref('')
  const failure = ref('')
  const requirement = ref('')
  const scope = ref([])
  const skill = ref('CONTRACT')
  const selectedCase = ref('')
  const currentCase = computed(() => run.value?.results.find(item => item.caseId === selectedCase.value) || run.value?.results[0])
  const allowed = computed(() => inspection.value?.operations.filter(item => item.allowed) || [])
  const scopedOperations = computed(() => allowed.value.filter(operation =>
    !Array.isArray(project.value.operationIds) || project.value.operationIds.includes(operation.operationId)))
  let inspectionVersion = 0

  const status = {
    READY: ['准备中', 'info'], RUNNING: ['执行中', 'primary'], PAUSED: ['已暂停', 'warning'],
    COMPLETED: ['全部通过', 'success'], REVIEW_REQUIRED: ['待复查', 'warning'],
    INTERRUPTED: ['已中断', 'danger'], PASS: ['通过', 'success'], FAIL: ['失败', 'danger'],
    ERROR: ['错误', 'danger'], SKIPPED: ['跳过', 'info'],
  }

  function log(message, tone = 'info') {
    trace.value.push({ message, tone, time: new Date().toLocaleTimeString('zh-CN', { hour12: false }) })
  }

  async function inspect() {
    const version = ++inspectionVersion
    inspectBusy.value = true
    try {
      const result = await api('/inspect', { openApi: project.value.openApi, targetBaseUrl: project.value.targetBaseUrl })
      if (version !== inspectionVersion) return
      inspection.value = result
      connected.value = true
      scope.value = scope.value.filter(id => scopedOperations.value.some(operation => operation.operationId === id))
    } catch (error) {
      if (version !== inspectionVersion) return
      inspection.value = null
      connected.value = false
      ElMessage.error(error.message)
    } finally {
      if (version === inspectionVersion) inspectBusy.value = false
    }
  }

  async function selectProject(id) {
    if (busy.value || id === projectId.value) return
    projectId.value = id
    inspection.value = null
    plan.value = null
    planInput.value = null
    scope.value = []
    trace.value = []
    failure.value = ''
    await inspect()
  }

  async function storeProject(input) {
    const result = await api('/inspect', { openApi: input.openApi, targetBaseUrl: input.targetBaseUrl })
    const previous = projects.value.find(item => item.id === input.id)
    const next = { ...input, id: input.id || crypto.randomUUID(), name: input.name.trim() || result.title || '未命名项目',
      targetBaseUrl: result.targetBaseUrl,
      revision: previous?.openApi === input.openApi ? previous.revision : crypto.randomUUID() }
    projects.value = [...projects.value.filter(item => item.id !== next.id), next]
    save(projectKey, projects.value)
    if (projectId.value === next.id) {
      inspection.value = result
      scope.value = []
      plan.value = null
      planInput.value = null
    } else await selectProject(next.id)
    connected.value = true
    ElMessage.success('项目已保存')
  }

  function saveProjectScope(operationIds) {
    const next = { ...project.value, operationIds: [...operationIds] }
    projects.value = projects.value.map(item => item.id === next.id ? next : item)
    save(projectKey, projects.value)
    scope.value = []
    plan.value = null
    planInput.value = null
    ElMessage.success('项目接口范围已保存')
  }

  async function refreshHistory() {
    historyBusy.value = true
    try { history.value = await api('/runs'); connected.value = true }
    catch (error) { ElMessage.error(error.message) }
    finally { historyBusy.value = false }
  }

  async function generate() {
    if (!requirement.value.trim() || busy.value || !scopedOperations.value.length) return
    failure.value = ''
    busy.value = 'planning'
    plan.value = null
    planInput.value = null
    trace.value = []
    log('已提交测试需求')
    const operationIds = scope.value.length ? [...scope.value] : scopedOperations.value.map(item => item.operationId)
    const input = { openApi: project.value.openApi, operationIds, requirement: requirement.value.trim(),
      skill: skill.value, projectId: project.value.id }
    try {
      await stream('/stream', input, (event, data) => {
        if (event === 'stage') log(data.message)
        if (event === 'plan') {
          plan.value = data
          planInput.value = { projectId: project.value.id, revision: project.value.revision, operationIds,
            targetBaseUrl: inspection.value.targetBaseUrl, projectName: project.value.name }
          log('规划完成 · ' + data.testCases.length + ' 个用例', 'success')
        }
      })
      if (!plan.value) throw new Error('规划数据流已断开')
    } catch (error) {
      failure.value = error.message
      log(error.message, 'danger')
    } finally { busy.value = '' }
  }

  function remember(id, meta, draft) {
    if (runDrafts.value[id]) return
    const entries = [[id, { ...meta, plan: draft }], ...Object.entries(runDrafts.value)].slice(0, 12)
    runDrafts.value = Object.fromEntries(entries)
    save(runKey, runDrafts.value)
  }

  async function execute(draft, meta, resumeId, maxSteps, onStart) {
    if (busy.value || !draft?.testCases?.length || !meta) return false
    const source = projects.value.find(item => item.id === meta.projectId)
    if (!source || source.revision !== meta.revision) {
      ElMessage.warning('原项目文档已更新或不可用，请重新生成计划')
      return false
    }
    const operationIds = Array.isArray(source.operationIds)
      ? source.operationIds.filter(id => !Array.isArray(meta.operationIds) || meta.operationIds.includes(id))
      : meta.operationIds
    const confirm = await ElMessageBox.confirm(
      '将在 ' + (meta.targetBaseUrl || '默认测试服务') + ' ' + (resumeId ? '恢复剩余用例。' : '发送计划中的测试请求。'),
      resumeId ? '恢复执行' : '确认执行', { type: 'warning', confirmButtonText: '执行', cancelButtonText: '取消' },
    ).catch(() => null)
    if (!confirm || busy.value) return false
    busy.value = 'running'
    onStart?.()
    failure.value = ''
    run.value = null
    selectedCase.value = ''
    trace.value = []
    log(resumeId ? '正在恢复运行' : '已确认测试计划')
    let finished = false
    let count = 0
    try {
      await stream('/runs/stream', { openApi: source.openApi, plan: draft, targetBaseUrl: meta.targetBaseUrl,
        resumeId: resumeId || null, maxSteps: maxSteps || null, operationIds }, (event, data) => {
        if (event === 'stage') log(data.message)
        if (event !== 'checkpoint' && event !== 'done') return
        run.value = data
        remember(data.runId, meta, draft)
        for (const item of data.results.slice(count)) log(item.caseName + ' · ' + status[item.outcome][0], status[item.outcome][1])
        count = data.results.length
        if (event === 'checkpoint' && data.inFlightCase) log('正在执行 ' + data.inFlightCase)
        if (event === 'done') {
          log('运行结束 · ' + status[data.status][0], status[data.status][1])
          finished = true
        }
      })
      if (!finished) throw new Error('数据流已断开，可在历史任务查看运行状态')
    } catch (error) {
      failure.value = error.message
      log(error.message, 'danger')
      ElMessage.error(error.message)
    } finally {
      busy.value = ''
      await refreshHistory()
    }
    return finished
  }

  async function openRun(id) {
    try { run.value = await api('/runs/' + id); selectedCase.value = ''; return true }
    catch (error) { ElMessage.error(error.message); return false }
  }

  function canReplay(id) {
    const prior = runDrafts.value[id]
    const source = prior && projects.value.find(item => item.id === prior.projectId && item.revision === prior.revision)
    return Boolean(source)
  }

  return { projects, project, projectId, inspection, inspectBusy, connected, history, historyBusy, run, plan, planInput,
    trace, busy, failure, requirement, scope, skill, selectedCase, currentCase, allowed, scopedOperations, status, runDrafts,
    inspect, selectProject, storeProject, saveProjectScope, refreshHistory, generate, execute, openRun, canReplay }
}
