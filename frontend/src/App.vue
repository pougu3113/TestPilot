<script setup>
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Aim, Files, Connection, DataAnalysis, Clock, FolderOpened, UploadFilled, Plus, Refresh, VideoPlay, CircleCheck, Document, Tickets, Monitor, SwitchButton } from '@element-plus/icons-vue'
import { useWorkspace } from './workspace'
import { knowledgeRequest } from './knowledge'

const {
  projects, project, projectId, inspection, inspectBusy, connected, history, historyBusy, run, plan, planInput,
  trace, busy, failure, requirement, scope, skill, selectedCase, currentCase, allowed, scopedOperations, status, runDrafts,
  inspect, selectProject, storeProject, saveProjectScope, refreshHistory, generate, execute, openRun, canReplay,
} = useWorkspace()

const views = [
  { id: 'workbench', name: 'Agent 工作台', icon: Connection, description: '描述测试需求，审阅计划并跟踪接口执行。' },
  { id: 'projects', name: '项目管理', icon: FolderOpened, description: '管理 OpenAPI 契约、测试环境和项目知识库。' },
  { id: 'plans', name: '测试计划', icon: Tickets, description: '审阅用例、依赖关系及测试依据。' },
  { id: 'reports', name: '测试报告', icon: DataAnalysis, description: '查看每条用例的 HTTP 交换和断言结果。' },
  { id: 'history', name: '历史任务', icon: Clock, description: '查阅已保存的运行记录与执行结果。' },
]
const resolvePage = () => views.some(item => item.id === location.hash.slice(1)) ? location.hash.slice(1) : 'workbench'
const page = ref(resolvePage())
const active = computed(() => views.find(item => item.id === page.value))
const modal = ref(false)
const scopeModal = ref(false)
const scopeDraft = ref([])
const saving = ref(false)
const documentInput = ref(null)
const knowledgeInput = ref(null)
const form = ref({})
const docs = ref([])
const ragEnabled = ref(false)
const docsBusy = ref(false)
const uploadKind = ref('business')
const docError = ref('')
const logBox = ref(null)
const maxSteps = ref(null)
const fileText = computed(() => inspection.value?.title || project.value.name)
const stats = computed(() => [
  { label: '可测试接口', value: inspection.value ? scopedOperations.value.length : '—', icon: Files, detail: '当前项目接口范围', tone: 'mint' },
  { label: '计划用例', value: plan.value?.testCases?.length ?? '—', icon: Tickets, detail: '当前审阅计划', tone: 'violet' },
  { label: '已接收响应', value: run.value?.evaluation?.requestsWithResponse ?? '—', icon: CircleCheck, detail: '最近查看的运行', tone: 'blue' },
])

const pretty = value => value == null ? '—' : (typeof value === 'string' ? value : JSON.stringify(value, null, 2))
const namedStatus = value => status[value] || [value || '—', 'info']
const date = time => time ? new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium', timeStyle: 'short' }).format(time) : '—'
const routeTone = method => ({ GET: 'success', POST: 'primary', PATCH: 'warning', PUT: 'warning', DELETE: 'danger' }[method] || 'info')

function go(view) { page.value = view; location.hash = view }
onMounted(async () => {
  window.addEventListener('hashchange', () => { page.value = resolvePage() })
  await inspect()
  await loadDocs()
})
watch(page, value => { if (value === 'history') refreshHistory() })
watch(projectId, () => { docs.value = []; ragEnabled.value = false; loadDocs() })
watch(() => trace.value.length, async () => {
  await nextTick()
  if (logBox.value) logBox.value.scrollTop = logBox.value.scrollHeight
})

function edit(newProject) {
  form.value = newProject ? { name: '', filename: '', openApi: null, targetBaseUrl: inspection.value?.targetBaseUrl || '' }
    : { ...project.value, targetBaseUrl: inspection.value?.targetBaseUrl || project.value.targetBaseUrl || '' }
  modal.value = true
}

function editScope() {
  scopeDraft.value = scopedOperations.value.map(item => item.operationId)
  scopeModal.value = true
}

function applyScope() {
  saveProjectScope(scopeDraft.value)
  scopeModal.value = false
}

async function chooseOpenApi(event) {
  const file = event.target.files?.[0]
  if (file) {
    try {
      if (file.size > 1_000_000) throw new Error('OpenAPI 文档不能超过 1 MB')
      form.value.openApi = await file.text()
      form.value.filename = file.name
    } catch (error) { ElMessage.error(error.message) }
  }
  event.target.value = ''
}

async function acceptProject() {
  if (!form.value.id && (!form.value.openApi || !form.value.name.trim())) {
    ElMessage.warning('请输入项目名称并导入 OpenAPI 文档')
    return
  }
  saving.value = true
  try { await storeProject(form.value); modal.value = false; await loadDocs() }
  catch (error) { ElMessage.error(error.message) }
  finally { saving.value = false }
}

async function loadDocs() {
  const id = projectId.value
  try {
    const result = await knowledgeRequest(id)
    if (id !== projectId.value) return
    docs.value = result.documents
    ragEnabled.value = result.enabled
    docError.value = ''
  } catch (error) {
    if (id === projectId.value) { docs.value = []; ragEnabled.value = false; docError.value = error.message }
  }
}

async function uploadKnowledge(event) {
  const files = [...event.target.files]
  event.target.value = ''
  const owner = projectId.value
  docsBusy.value = true
  try {
    for (const file of files) {
      const formData = new FormData()
      formData.set('file', file)
      formData.set('kind', uploadKind.value)
      await knowledgeRequest(owner, '', { method: 'POST', body: formData })
    }
    ElMessage.success('资料已建立索引')
  } catch (error) { ElMessage.error(error.message) }
  finally { docsBusy.value = false; await loadDocs() }
}

async function removeDoc(id) {
  try { await knowledgeRequest(projectId.value, '/' + id, { method: 'DELETE' }); await loadDocs() }
  catch (error) { ElMessage.error(error.message) }
}

async function generatePlan() {
  await generate()
  if (plan.value) ElMessage.success('测试计划已生成')
}

async function openReport(id) {
  if (await openRun(id)) go('reports')
}

async function start(draft = plan.value, meta = planInput.value, resumeId = null) {
  const result = await execute(draft, meta, resumeId, maxSteps.value, () => go('workbench'))
  if (result) go('reports')
}

function replay(id, resume = false) {
  const snapshot = runDrafts.value[id]
  if (snapshot) start(snapshot.plan, snapshot, resume ? id : null)
}
</script>

<template>
  <div class="shell">
    <aside class="sidebar">
      <a class="brand" href="#workbench"><span class="brand-mark"><el-icon><Aim /></el-icon></span><span>TestPilot<small>接口测试平台</small></span></a>
      <p class="nav-label">工作空间</p>
      <nav class="nav" aria-label="工作空间">
        <button v-for="view in views" :key="view.id" :class="{ active: page === view.id }"
          :aria-current="page === view.id ? 'page' : undefined" @click="go(view.id)">
          <el-icon><component :is="view.icon" /></el-icon>{{ view.name }}
        </button>
      </nav>
      <div class="sidebar-footer"><el-icon><Monitor /></el-icon><span>本地工作空间</span></div>
    </aside>

    <div class="workspace">
      <header class="topbar">
        <div class="crumb"><span>工作空间</span><b>/</b>{{ active.name }}</div>
        <div class="top-actions">
          <el-select :model-value="projectId" :disabled="Boolean(busy)" aria-label="当前项目" size="default" @change="selectProject">
            <el-option v-for="item in projects" :key="item.id" :value="item.id" :label="item.name" />
          </el-select>
          <button class="connection" :class="{ online: connected }" @click="inspect" :disabled="inspectBusy" title="重新检查后端连接">
            <i></i>{{ connected ? '后端已连接' : '连接后端' }}
          </button>
        </div>
      </header>

      <main class="main">
        <div class="page-heading">
          <div><h1>{{ active.name }}</h1><p>{{ active.description }}</p></div>
          <el-button v-if="page === 'projects'" type="primary" :icon="Plus" :disabled="Boolean(busy)" @click="edit(true)">新建项目</el-button>
          <el-button v-if="page === 'history'" :icon="Refresh" :loading="historyBusy" @click="refreshHistory">刷新</el-button>
        </div>

        <template v-if="page === 'workbench'">
          <section class="stats" aria-label="执行概况">
            <div v-for="item in stats" :key="item.label" class="panel stat">
              <span class="stat-icon" :class="item.tone"><el-icon><component :is="item.icon" /></el-icon></span>
              <div><span>{{ item.label }}</span><strong>{{ item.value }}</strong><small>{{ item.detail }}</small></div>
            </div>
          </section>
          <div class="work-grid">
            <section class="panel form-panel">
              <div class="panel-heading"><span class="heading-icon"><el-icon><Aim /></el-icon></span><div><h2>测试任务</h2><p>从当前项目的接口契约生成计划</p></div></div>
              <el-form label-position="top" @submit.prevent="generatePlan">
                <el-form-item label="测试需求">
                  <el-input v-model="requirement" type="textarea" :rows="6" maxlength="6000" show-word-limit
                    placeholder="例如：验证网关健康检查在服务正常时返回 HTTP 200，并检查响应符合契约。" :disabled="Boolean(busy)" />
                </el-form-item>
                <div class="field-grid">
                  <el-form-item label="规划技能">
                    <el-select v-model="skill" :disabled="Boolean(busy)">
                      <el-option label="契约测试" value="CONTRACT" /><el-option label="边界测试" value="BOUNDARY" /><el-option label="业务流程" value="WORKFLOW" />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="接口范围">
                    <el-select v-model="scope" multiple collapse-tags filterable :disabled="Boolean(busy)" placeholder="项目范围内全部接口">
                      <el-option v-for="operation in scopedOperations" :key="operation.operationId" :value="operation.operationId" :label="operation.operationId" />
                    </el-select>
                  </el-form-item>
                </div>
                <p v-if="ragEnabled && docs.length" class="rag-hint"><el-icon><Document /></el-icon>将检索当前项目的 {{ docs.length }} 份资料。</p>
                <el-alert v-if="failure" :title="failure" type="error" :closable="false" show-icon />
                <div class="form-footer">
                  <span><el-icon><Monitor /></el-icon>{{ inspection?.targetBaseUrl || '未连接测试服务' }}</span>
                  <el-button native-type="submit" type="primary" :icon="SwitchButton" :loading="busy === 'planning'"
                    :disabled="Boolean(busy) || !requirement.trim() || !scopedOperations.length">生成测试计划</el-button>
                </div>
              </el-form>
            </section>
            <section class="panel activity">
              <div class="panel-heading"><span class="heading-icon"><el-icon><Connection /></el-icon></span><div><h2>实时执行</h2><p>规划、校验与逐用例进度</p></div><el-tag class="push" :type="busy ? 'success' : 'info'" effect="plain">{{ busy ? 'SSE 进行中' : '空闲' }}</el-tag></div>
              <div class="console" ref="logBox" role="log" aria-live="polite">
                <div v-if="!trace.length" class="console-empty"><el-icon><Tickets /></el-icon><p>等待提交测试任务</p></div>
                <div v-for="(item, index) in trace" :key="index" class="log-line" :class="item.tone">
                  <time>{{ item.time }}</time><span>{{ item.message }}</span>
                </div>
              </div>
              <div class="activity-footer">
                <span v-if="run">{{ namedStatus(run.status)[0] }} · {{ run.results.length }}/{{ run.totalCases }} 条</span>
                <span v-else-if="plan">{{ plan.testCases.length }} 条用例待审阅</span>
                <span v-else>提交后，事件将显示在这里。</span>
                <el-button v-if="plan" text type="primary" @click="go('plans')">查看计划</el-button>
                <el-button v-if="run" text type="primary" @click="go('reports')">查看报告</el-button>
              </div>
            </section>
          </div>
        </template>

        <template v-else-if="page === 'projects'">
          <section class="panel content-panel">
            <div class="section-head"><div><h2>{{ project.name }}</h2><p>{{ fileText }} · {{ inspection ? 'OpenAPI ' + inspection.openApiVersion : project.filename }}</p></div>
              <div class="inline-actions"><el-button :disabled="Boolean(busy) || !inspection" @click="editScope">编辑接口范围</el-button><el-button :disabled="Boolean(busy)" @click="edit(false)">配置项目</el-button></div></div>
            <dl class="project-meta"><div><dt>接口文档</dt><dd>{{ project.filename }}</dd></div><div><dt>目标服务</dt><dd class="mono">{{ inspection?.targetBaseUrl || project.targetBaseUrl || '—' }}</dd></div><div><dt>已选 / 已授权</dt><dd>{{ scopedOperations.length }} / {{ allowed.length }}</dd></div></dl>
            <el-table :data="inspection?.operations || []" v-loading="inspectBusy" empty-text="暂无接口，检查后端连接或导入契约">
              <el-table-column label="方法" width="104"><template #default="{row}"><el-tag :type="routeTone(row.method)" effect="plain">{{ row.method }}</el-tag></template></el-table-column>
              <el-table-column prop="path" label="接口路径" min-width="220" show-overflow-tooltip />
              <el-table-column prop="operationId" label="操作标识" min-width="150" />
              <el-table-column label="接口范围" width="126"><template #default="{row}">{{ !row.allowed ? '未授权' : scopedOperations.some(item => item.operationId === row.operationId) ? '已选中' : '未选中' }}</template></el-table-column>
            </el-table>
          </section>
          <section class="panel content-panel">
            <div class="section-head"><div><h2>项目知识库</h2><p>上传 PDF、Markdown、TXT 或 JSON。响应示例也可作为规划参考。</p></div>
              <div class="inline-actions"><el-select v-model="uploadKind" aria-label="资料类型"><el-option label="业务资料" value="business" /><el-option label="响应文档" value="response" /></el-select>
                <el-button :icon="UploadFilled" type="primary" :disabled="!ragEnabled || Boolean(busy)" :loading="docsBusy" @click="knowledgeInput.click()">上传资料</el-button></div></div>
            <input ref="knowledgeInput" hidden type="file" multiple accept=".pdf,.md,.txt,.json" @change="uploadKnowledge">
            <el-alert v-if="!ragEnabled" :title="docError || '当前后端未启用知识库，请使用项目的 RAG 启动脚本并刷新页面。'" type="info" :closable="false" />
            <el-table :data="docs" empty-text="还没有索引资料">
              <el-table-column prop="name" label="文件名" min-width="190" />
              <el-table-column label="类型" width="118"><template #default="{row}">{{ row.kind === 'response' ? '响应文档' : '业务资料' }}</template></el-table-column>
              <el-table-column prop="chunks" label="索引片段" width="100" />
              <el-table-column label="操作" width="90"><template #default="{row}"><el-popconfirm title="确定移除这份资料？" @confirm="removeDoc(row.id)"><template #reference><el-button type="danger" text :disabled="Boolean(busy)">移除</el-button></template></el-popconfirm></template></el-table-column>
            </el-table>
          </section>
        </template>

        <template v-else-if="page === 'plans'">
          <section v-if="!plan" class="panel"><el-empty description="还没有测试计划"><el-button type="primary" @click="go('workbench')">前往工作台</el-button></el-empty></section>
          <section v-else class="panel content-panel">
            <div class="section-head"><div><h2>{{ plan.taskName }}</h2><p>{{ plan.testCases.length }} 条用例 · {{ planInput?.projectName }}</p></div>
              <div class="inline-actions"><el-input-number v-model="maxSteps" :min="1" :max="20" controls-position="right" placeholder="全部用例" aria-label="本次执行用例上限" />
                <el-button type="primary" :icon="VideoPlay" :disabled="!plan.testCases.length || Boolean(busy)" @click="start()">执行计划</el-button></div></div>
            <el-alert v-for="warning in (plan.warnings || [])" :key="warning" :title="warning" type="warning" :closable="false" show-icon />
            <el-collapse>
              <el-collapse-item v-for="item in plan.testCases" :key="item.caseId" :name="item.caseId">
                <template #title><span class="case-id">{{ item.caseId }}</span><strong>{{ item.caseName }}</strong><span class="soft secondary-case">{{ item.operationId }}</span></template>
                <p>预期状态：{{ item.expectedResponse || '按实际状态匹配契约' }} · 依赖：{{ item.dependsOn?.join('、') || '无' }}</p>
                <p v-if="item.knowledgeIds?.length">知识来源：{{ item.knowledgeIds.join('、') }}</p>
                <pre>{{ pretty(item.request) }}</pre>
              </el-collapse-item>
            </el-collapse>
            <div v-if="plan.knowledgeSources?.length" class="sources"><h3>检索依据</h3>
              <details v-for="source in plan.knowledgeSources" :key="source.id"><summary>{{ source.id }} · {{ source.name }} · {{ source.section }}</summary><p>{{ source.excerpt }}</p></details>
            </div>
          </section>
        </template>

        <template v-else-if="page === 'reports'">
          <section v-if="!run" class="panel"><el-empty description="请选择历史运行或执行测试计划"><el-button type="primary" @click="go('history')">查看历史任务</el-button></el-empty></section>
          <template v-else>
            <section class="panel content-panel">
              <div class="section-head"><div><h2>{{ run.taskName }}</h2><p class="mono">{{ run.runId }}</p></div><el-tag :type="namedStatus(run.status)[1]">{{ namedStatus(run.status)[0] }}</el-tag></div>
              <dl class="report-metrics"><div><dt>已处理</dt><dd>{{ run.results.length }}/{{ run.totalCases }}</dd></div><div><dt>通过</dt><dd>{{ run.evaluation.passed }}</dd></div><div><dt>失败与错误</dt><dd>{{ run.evaluation.failed + run.evaluation.errors }}</dd></div><div><dt>断言</dt><dd>{{ run.evaluation.assertions }}</dd></div></dl>
              <el-table :data="run.results" highlight-current-row @row-click="row => selectedCase = row.caseId" empty-text="等待用例结果">
                <el-table-column prop="caseName" label="测试用例" min-width="180" />
                <el-table-column prop="operationId" label="操作" min-width="110" />
                <el-table-column label="结果" width="96"><template #default="{row}"><el-tag :type="namedStatus(row.outcome)[1]">{{ namedStatus(row.outcome)[0] }}</el-tag></template></el-table-column>
                <el-table-column prop="httpStatus" label="HTTP" width="80" />
                <el-table-column label="耗时" width="104"><template #default="{row}">{{ row.durationMs == null ? '—' : row.durationMs + ' ms' }}</template></el-table-column>
                <el-table-column width="84"><template #default="{row}"><el-button text type="primary" @click.stop="selectedCase = row.caseId">详情</el-button></template></el-table-column>
              </el-table>
              <el-button v-if="run.status === 'PAUSED' && canReplay(run.runId)" class="resume" type="primary" :disabled="Boolean(busy)" @click="replay(run.runId, true)">恢复运行</el-button>
            </section>
            <section v-if="currentCase" class="panel content-panel">
              <div class="section-head"><div><h2>{{ currentCase.caseName }}</h2><p>{{ currentCase.error || '实际 HTTP 交换记录 · 部分正文与参数值已脱敏' }}</p></div></div>
              <div class="evidence">
                <section><h3>请求</h3><pre>{{ pretty(currentCase.evidence?.request) }}</pre></section>
                <section><h3>响应</h3><pre>{{ pretty(currentCase.evidence?.response) }}</pre></section>
              </div>
              <h3>断言证据</h3>
              <el-table :data="currentCase.checks" empty-text="此用例没有断言记录">
                <el-table-column prop="source" label="来源" width="120" /><el-table-column prop="target" label="检查项" min-width="135" />
                <el-table-column prop="detail" label="证据" min-width="160" />
                <el-table-column label="结果" width="82"><template #default="{row}"><el-tag :type="row.passed ? 'success' : 'danger'">{{ row.passed ? '通过' : '失败' }}</el-tag></template></el-table-column>
              </el-table>
            </section>
          </template>
        </template>

        <template v-else>
          <section class="panel content-panel">
            <div class="section-head"><div><h2>运行记录</h2><p>最近 {{ history.length }} 条执行记录</p></div></div>
            <el-table :data="history" v-loading="historyBusy" empty-text="暂无运行记录">
              <el-table-column prop="taskName" label="任务名称" min-width="180" />
              <el-table-column label="状态" width="106"><template #default="{row}"><el-tag :type="namedStatus(row.status)[1]">{{ namedStatus(row.status)[0] }}</el-tag></template></el-table-column>
              <el-table-column label="进度" width="90"><template #default="{row}">{{ row.evaluation.processed }}/{{ row.evaluation.planned }}</template></el-table-column>
              <el-table-column label="更新时间" min-width="144"><template #default="{row}">{{ date(row.updatedAt) }}</template></el-table-column>
              <el-table-column label="操作" min-width="190"><template #default="{row}">
                <el-button text type="primary" @click="openReport(row.runId)">查看报告</el-button>
                <el-button text type="primary" :disabled="Boolean(busy) || !canReplay(row.runId)" @click="replay(row.runId, row.status === 'PAUSED')">{{ row.status === 'PAUSED' ? '恢复运行' : '重新执行' }}</el-button>
              </template></el-table-column>
            </el-table>
            <p class="footnote">重新执行和恢复需要当前浏览器中保存的计划与原项目文档。</p>
          </section>
        </template>
      </main>
    </div>

    <el-dialog v-model="scopeModal" title="编辑项目接口范围" width="min(92vw, 620px)">
      <el-select v-model="scopeDraft" multiple filterable clearable placeholder="选择项目可用的接口" aria-label="项目接口范围">
        <el-option v-for="item in allowed" :key="item.operationId" :value="item.operationId"
          :label="item.method + ' ' + item.path + ' · ' + item.operationId" />
      </el-select>
      <template #footer>
        <el-button @click="scopeDraft = allowed.map(item => item.operationId)">全选</el-button>
        <el-button type="primary" @click="applyScope">保存范围</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="modal" :title="form.id ? '配置项目' : '新建项目'" width="min(92vw, 520px)">
      <el-form label-position="top" @submit.prevent="acceptProject">
        <el-form-item label="项目名称"><el-input v-model="form.name" maxlength="80" /></el-form-item>
        <el-form-item label="目标服务"><el-select v-model="form.targetBaseUrl" filterable allow-create default-first-option placeholder="使用后端默认目标">
          <el-option v-for="target in (inspection?.targets || [])" :key="target" :value="target" />
        </el-select><small class="soft">地址须已配置在后端的测试目标列表中。</small></el-form-item>
        <el-form-item label="OpenAPI 文档">
          <input ref="documentInput" type="file" hidden accept=".yaml,.yml,.json" @change="chooseOpenApi">
          <el-button :icon="UploadFilled" @click="documentInput.click()">选择文件</el-button><span class="file-name">{{ form.filename || '支持 YAML、JSON' }}</span>
        </el-form-item>
      </el-form>
      <template #footer><el-button @click="modal = false">取消</el-button><el-button type="primary" :loading="saving" @click="acceptProject">保存</el-button></template>
    </el-dialog>
  </div>
</template>
