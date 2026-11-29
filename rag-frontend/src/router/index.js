import { createRouter, createWebHistory } from 'vue-router'
import { useUserStore } from '../stores/user'

const routes = [
  { path: '/login', name: 'Login', component: () => import('../views/login/Login.vue') },
  { path: '/change-password', name: 'ChangePassword', component: () => import('../views/login/ChangePassword.vue'), meta: { title: '修改密码', requiresAuth: true } },

  // 工作流分享运行页（需登录；分享态运行启用 safeMode 只读工具白名单）
  { path: '/share/workflow/:token', name: 'ShareWorkflow', component: () => import('../views/workflow/ShareWorkflow.vue'), meta: { title: '分享工作流', requiresAuth: true } },

  // 登录态分享聊天页（需登录；走 JWT 受保护接口，会话按登录用户名归属）
  { path: '/share/chat/:token', name: 'LoginShareChat', component: () => import('../views/chat/ShareChat.vue'), meta: { title: '分享对话（登录态）', requiresAuth: true } },

  // 免登录分享页（token 范围/有效期/密码由后端校验）
  { path: '/share/:token', name: 'ShareChat', component: () => import('../views/chat/PublicShareChat.vue'), meta: { title: '分享对话', requiresAuth: false } },
  
  // 管理端布局
  {
    path: '/',
    component: () => import('../components/Layout.vue'),
    redirect: '/kb',
    children: [
      { path: 'kb', name: 'KnowledgeBase', component: () => import('../views/kb/KnowledgeBase.vue'), meta: { title: '知识库管理' } },
      { path: 'kb/:id/files', name: 'KBFiles', component: () => import('../views/kb/KBFiles.vue'), meta: { title: '文件管理' } },
      { path: 'kb/:id/connectors', name: 'KBConnectors', component: () => import('../views/kb/KBConnectors.vue'), meta: { title: '数据源连接器' } },
      { path: 'kb/:id/search', name: 'KBSearch', component: () => import('../views/kb/KBSearch.vue'), meta: { title: '知识库搜索' } },
      { path: 'kb/:id/evaluation', name: 'KBEvaluation', component: () => import('../views/kb/KBEvaluation.vue'), meta: { title: '检索评测' } },
      { path: 'models/chat', name: 'ChatModels', component: () => import('../views/models/ChatModels.vue'), meta: { title: '大模型管理' } },
      { path: 'models/embedding', name: 'EmbeddingModels', component: () => import('../views/models/EmbeddingModels.vue'), meta: { title: '嵌入模型管理' } },
      { path: 'models/rerank', name: 'RerankModels', component: () => import('../views/models/RerankModels.vue'), meta: { title: '重排序模型' } },
      { path: 'chat/windows', name: 'ChatWindows', component: () => import('../views/chat-admin/ChatWindows.vue'), meta: { title: '聊天窗口' } },
      { path: 'prompt/templates', name: 'PromptTemplates', component: () => import('../views/prompt/PromptTemplates.vue'), meta: { title: 'Prompt 模板' } },
      { path: 'chat/windows/:id/playground', name: 'ChatPlayground', component: () => import('../views/chat/ChatPlayground.vue'), meta: { title: '调试对话' } },
      { path: 'tools', name: 'Tools', component: () => import('../views/tools/ToolManagement.vue'), meta: { title: '工具管理' } },
      { path: 'workflows', name: 'Workflows', component: () => import('../views/workflow/WorkflowList.vue'), meta: { title: '工作流编排' } },
      { path: 'workflows/:id/edit', name: 'WorkflowEditor', component: () => import('../views/workflow/WorkflowEditor.vue'), meta: { title: '工作流编辑器' } },
      { path: 'multi-agent/crews', name: 'MultiAgentCrews', component: () => import('../views/multi-agent/MultiAgentCrews.vue'), meta: { title: '多 Agent 协作' } },
      { path: 'multi-agent/playground', name: 'MultiAgentPlayground', component: () => import('../views/multi-agent/MultiAgentPlayground.vue'), meta: { title: '多 Agent 运行调试' } },
      { path: 'admin/stats', name: 'AdminStats', component: () => import('../views/admin/AdminStats.vue'), meta: { title: '审计与统计', perm: 'audit:view' } },
      { path: 'admin/tasks', name: 'RunningTasks', component: () => import('../views/admin/RunningTasks.vue'), meta: { title: '运行中任务', requiresAdmin: true } },
      { path: 'admin/scheduler', name: 'SchedulerCenter', component: () => import('../views/admin/SchedulerCenter.vue'), meta: { title: '调度中心', requiresAdmin: true } },
      { path: 'open-access', name: 'OpenAccess', component: () => import('../views/open/PublicAccess.vue'), meta: { title: '开放平台', permAny: ['apikey:manage', 'share:manage'] } },
      { path: 'admin/quota', name: 'QuotaManagement', component: () => import('../views/admin/QuotaManagement.vue'), meta: { title: '用户配额管理', requiresAdmin: true } },
      { path: 'admin/tenants', name: 'TenantManagement', component: () => import('../views/admin/TenantManagement.vue'), meta: { title: '租户管理', requiresAdmin: true } },
      { path: 'admin/users', name: 'UserManagement', component: () => import('../views/admin/UserManagement.vue'), meta: { title: '用户管理', requiresAdmin: true } },
      { path: 'admin/roles', name: 'RoleManagement', component: () => import('../views/admin/RoleManagement.vue'), meta: { title: '角色管理', requiresAdmin: true } },
      { path: 'my/quota', name: 'MyQuota', component: () => import('../views/admin/MyQuota.vue'), meta: { title: '我的配额' } }
    ]
  },
  { path: '/:pathMatch(.*)*', redirect: '/' }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

// 路由守卫
router.beforeEach(async (to) => {
  const userStore = useUserStore()

  if (to.path.startsWith('/login')) {
    return true
  }

  // 免登录分享页：不需要登录（后端按 token 校验有效期/密码/范围）
  if (to.path.startsWith('/share/') && to.meta?.requiresAuth === false) {
    return true
  }

  if (!userStore.isLoggedIn) {
    // 未登录访问任何页面（含分享页）→ 跳登录页并带 redirect，登录后回跳
    return { path: '/login', query: { redirect: to.fullPath } }
  }

  // 外部 token 由宿主系统注入 localStorage 后，首次进入需拉取 /auth/me 填充角色
  if (!userStore.hydrated) {
    try {
      // 动态引入，避免 router → api → request → router 的循环依赖
      const { getMe } = await import('../api')
      const res = await getMe()
      userStore.hydrate(res.data)
    } catch (e) {
      userStore.logout()
      return { path: '/login', query: { redirect: to.fullPath } }
    }
  }

  // 首登强制改密：本地账号未改密时，除改密页外一律重定向
  if (userStore.passwordMustChange && to.path !== '/change-password') {
    return { path: '/change-password', query: { redirect: to.fullPath } }
  }

  // 管理页面：按后端返回的角色判断（后端接口另有 admin 校验）
  if (to.meta?.requiresAdmin && !userStore.isAdmin) {
    return { path: '/' }
  }

  // 权限码守卫：无对应权限的入口直接回首页，避免看到管理端页面
  if (to.meta?.perm && !userStore.hasPerm(to.meta.perm)) {
    return { path: '/' }
  }
  if (Array.isArray(to.meta?.permAny) && to.meta.permAny.length
      && !to.meta.permAny.some((code) => userStore.hasPerm(code))) {
    return { path: '/' }
  }

  return true
})

export default router
