import 'vue-router'

declare module 'vue-router' {
  interface RouteMeta {
    /** 浏览器标题与顶栏标题 */
    title?: string
    /** 无需登录即可访问 */
    public?: boolean
    /** 需要有效登录会话 */
    requiresAuth?: boolean
    /** 访问该路由所需的权限编码（通常为对应的 MENU 资源 code） */
    permission?: string
  }
}
