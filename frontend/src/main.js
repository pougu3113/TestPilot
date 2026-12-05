import { createApp, h } from 'vue'
import {
  ElAlert, ElButton, ElCollapse, ElCollapseItem, ElConfigProvider, ElDialog, ElEmpty, ElForm, ElFormItem,
  ElIcon, ElInput, ElInputNumber, ElLoading, ElOption, ElPopconfirm, ElSelect, ElTable, ElTableColumn, ElTag,
} from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'
import './style.css'
import App from './App.vue'

const app = createApp({ render: () => h(ElConfigProvider, { locale: zhCn }, () => h(App)) })
for (const component of [
  ElAlert, ElButton, ElCollapse, ElCollapseItem, ElDialog, ElEmpty, ElForm, ElFormItem, ElIcon,
  ElInput, ElInputNumber, ElOption, ElPopconfirm, ElSelect, ElTable, ElTableColumn, ElTag,
]) app.component(component.name, component)
app.use(ElLoading).mount('#app')
