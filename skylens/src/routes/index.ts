import { createRouter, createWebHistory } from "vue-router";
import { useWorkspace } from "../stores/workspace";
import DefaultLayout from "../views/layout/DefaultLayout.vue";
const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: "/login", component: () => import("../views/pages/Login.vue") },
    {
      path: "/",
      component: DefaultLayout,
      children: [
        { path: "", redirect: "/dashboard" },
        {
          path: "dashboard",
          component: () => import("../views/pages/Dashboard.vue"),
        },
        { path: "tasks", component: () => import("../views/pages/Tasks.vue") },
        { path: "live", component: () => import("../views/pages/Live.vue") },
        {
          path: "review",
          component: () => import("../views/pages/Review.vue"),
        },
        {
          path: "knowledge",
          component: () => import("../views/pages/Knowledge.vue"),
        },
        {
          path: "devices",
          component: () => import("../views/pages/Devices.vue"),
        },
      ],
    },
    { path: "/:pathMatch(.*)*", redirect: "/" },
  ],
});
router.beforeEach(async (to) => {
  const store = useWorkspace();
  try {
    await store.restore();
  } catch {
    return to.path === "/login" ? true : "/login";
  }
  if (!store.user) return to.path === "/login" ? true : "/login";
  if (to.path === "/login") return store.home;
  if (store.role === "field" && ["/review", "/dashboard"].includes(to.path))
    return "/tasks";
  if (store.role !== "field" && ["/tasks", "/live"].includes(to.path))
    return store.home;
});
export default router;
