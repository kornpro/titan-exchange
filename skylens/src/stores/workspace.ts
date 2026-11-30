import { defineStore } from "pinia";
import { ref, computed } from "vue";
import { api, type SharedState } from "../services/api";
export type Role = "field" | "lead" | "admin";
export type User = { username: string; name: string; role: Role };
export const roleNames = {
  field: "정비사",
  lead: "정비 책임자",
  admin: "운영 관리자",
};
export const useWorkspace = defineStore("workspace", () => {
  const state = ref<SharedState>({
    revision: 0,
    tasks: [],
    records: [],
    events: [],
  });
  const online = ref(false);
  const user = ref<User | null>(null);
  const ready = ref(false);
  const role = computed(() => user.value?.role || null);
  const selected = ref("SL-2401");
  const notice = ref("");
  const task = computed(
    () =>
      state.value.tasks
        .filter(
          (t) => role.value !== "field" || t.assignee === user.value?.name,
        )
        .find((t) => t.id === selected.value) ||
      state.value.tasks.find(
        (t) => role.value !== "field" || t.assignee === user.value?.name,
      ),
  );
  const waiting = computed(
    () => state.value.records.filter((r) => r.status === "검토 대기").length,
  );
  const connect = ref<{ secure: boolean; cloud: boolean; urls: string[] }>({
    secure: false,
    cloud: false,
    urls: [],
  });
  let events: EventSource | undefined;
  let timer: ReturnType<typeof setTimeout>;
  let loading: Promise<void> | undefined;
  const home = computed(() =>
    role.value === "field"
      ? "/tasks"
      : role.value === "lead"
        ? "/review"
        : "/dashboard",
  );
  function notify(message: string) {
    notice.value = message;
    clearTimeout(timer);
    timer = setTimeout(() => (notice.value = ""), 7000);
  }
  function start() {
    if (events || !user.value) return;
    events = new EventSource("/api/events");
    events.onmessage = (e) => {
      state.value = JSON.parse(e.data);
      online.value = true;
    };
    events.onerror = () => {
      online.value = false;
      api
        .me()
        .then((d) => {
          if (!d.user) {
            clear();
            location.assign("/login");
          }
        })
        .catch(() => {});
    };
    api
      .connect()
      .then((d) => (connect.value = d))
      .catch(() => {});
  }
  function stop() {
    events?.close();
    events = undefined;
    online.value = false;
    clearTimeout(timer);
  }
  function clear() {
    stop();
    user.value = null;
    state.value = { revision: 0, tasks: [], records: [], events: [] };
    localStorage.removeItem("skylens-drafts");
    localStorage.removeItem("skylens-pending");
  }
  async function restore() {
    if (ready.value) return;
    if (!loading)
      loading = api
        .me()
        .then((d) => {
          user.value = d.user;
          ready.value = true;
          start();
        })
        .finally(() => (loading = undefined));
    await loading;
  }
  async function login(username: string, password: string, role: Role) {
    const data = await api.login(username, password, role);
    user.value = data.user;
    ready.value = true;
    start();
  }
  async function logout() {
    await api.logout();
    clear();
  }
  async function action(body: object) {
    state.value = await api.action(body);
  }
  return {
    state,
    online,
    user,
    ready,
    role,
    selected,
    notice,
    task,
    waiting,
    connect,
    home,
    notify,
    start,
    stop,
    restore,
    action,
    login,
    logout,
  };
});
