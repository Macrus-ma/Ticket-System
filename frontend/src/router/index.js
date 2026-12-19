import { createRouter, createWebHistory } from 'vue-router'
import { useAuth } from '../composables/useAuth'

const routes = [
  {
    path: '/',
    redirect: '/programs'
  },
  {
    path: '/login',
    name: 'login',
    component: () => import('../views/Login.vue'),
    meta: { guestOnly: true, title: '登录' }
  },
  {
    path: '/programs',
    name: 'programs',
    component: () => import('../views/ProgramList.vue'),
    meta: { title: '演出列表' }
  },
  {
    path: '/programs/:id',
    name: 'program-detail',
    component: () => import('../views/ProgramDetail.vue'),
    meta: { requiresAuth: true, title: '演出详情' }
  },
  {
    path: '/orders',
    name: 'orders',
    component: () => import('../views/Orders.vue'),
    meta: { requiresAuth: true, title: '我的订单' }
  },
  {
    path: '/tickets',
    name: 'tickets',
    component: () => import('../views/Tickets.vue'),
    meta: { requiresAuth: true, title: '我的票夹' }
  },
  {
    path: '/notifications',
    name: 'notifications',
    component: () => import('../views/Notifications.vue'),
    meta: { requiresAuth: true, title: '通知中心' }
  },
  {
    path: '/ai-chat',
    name: 'ai-chat',
    component: () => import('../views/AiChat.vue'),
    meta: { requiresAuth: true, title: 'AI 助手' }
  },
  {
    path: '/admin',
    name: 'admin',
    component: () => import('../views/Admin.vue'),
    meta: { requiresAuth: true, requiresAdmin: true, title: '管理后台' }
  },
  {
    path: '/admin/tickets',
    name: 'ticket-admin',
    component: () => import('../views/TicketAdmin.vue'),
    meta: { requiresAuth: true, requiresAdmin: true, title: '票务管理' }
  },
  {
    path: '/admin/knowledge',
    name: 'agent-knowledge',
    component: () => import('../views/AgentKnowledge.vue'),
    meta: { requiresAuth: true, requiresAdmin: true, title: '知识库管理' }
  },
  {
    path: '/checker',
    name: 'checker',
    component: () => import('../views/Checker.vue'),
    meta: { requiresAuth: true, requiresChecker: true, title: '核销台' }
  },
  {
    path: '/monitor',
    name: 'monitor',
    component: () => import('../views/Monitor.vue'),
    meta: { requiresAuth: true, requiresAdmin: true, title: '监控中心' }
  },
  {
    path: '/admin/pay-reconcile',
    name: 'pay-reconcile',
    component: () => import('../views/PayReconcile.vue'),
    meta: { requiresAuth: true, requiresAdmin: true, title: '渠道对账' }
  },
  {
    path: '/:pathMatch(.*)*',
    redirect: '/programs'
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior(to, from, savedPosition) {
    if (savedPosition) return savedPosition
    if (to.name === 'programs' && from.name === to.name) return false
    return { top: 0 }
  }
})

router.beforeEach(async (to) => {
  const { isLoggedIn, isAdmin, isChecker, restoreSession } = useAuth()
  try {
    await restoreSession()
  } catch {
    // 会话服务异常时保留公开页面，由全局状态提示请求失败。
    return to.meta.requiresAuth ? { name: 'programs' } : true
  }

  if (to.meta.requiresAuth && !isLoggedIn.value) {
    return {
      name: 'login',
      query: { redirect: to.fullPath }
    }
  }

  if (to.meta.requiresAdmin && !isAdmin.value) {
    return {
      name: 'programs',
      query: { notice: 'forbidden' }
    }
  }

  if (to.meta.requiresChecker && !isAdmin.value && !isChecker.value) {
    return {
      name: 'programs',
      query: { notice: 'forbidden' }
    }
  }

  if (to.meta.guestOnly && isLoggedIn.value) {
    return { name: 'programs' }
  }

  return true
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 票务中心` : '票务中心'
})

export default router
