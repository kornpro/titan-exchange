import { defineStore } from "pinia";
import { ref, computed } from "vue";
import { api, type SharedState } from "../services/api";
export type Role = "field" | "lead" | "admin";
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
  const role = ref<Role | null>(
    sessionStorage.getItem("skylens-role") as Role | null,
  );
  const selected = ref("SL-2401");
  const notice = ref("");
  const task = computed(
    () =>
      state.value.tasks.find((t) => t.id === selected.value) ||
      state.value.tasks[0],
  );
  const waiting = computed(
    () => state.value.records.filter((r) => r.status === "검토 대기").length,
  );
  const connect = ref<{ secure: boolean; urls: string[] }>({
    secure: false,
    urls: [],
  });
  let events: EventSource | undefined;
  let timer: ReturnType<typeof setTimeout>;
  function notify(message: string) {
    notice.value = message;
    clearTimeout(timer);
    timer = setTimeout(() => (notice.value = ""), 7000);
  }
  function start() {
    if (events) return;
    events = new EventSource("/api/events");
    events.onmessage = (e) => {
      state.value = JSON.parse(e.data);
      online.value = true;
    };
    events.onerror = () => (online.value = false);
    api
      .connect()
      .then((d) => (connect.value = d))
      .catch(() => {});
  }
  function stop() {
    events?.close();
    events = undefined;
    clearTimeout(timer);
  }
  async function action(body: object) {
    state.value = await api.action(body);
  }
  function login(value: Role) {
    role.value = value;
    sessionStorage.setItem("skylens-role", value);
  }
  function logout() {
    role.value = null;
    sessionStorage.removeItem("skylens-role");
  }
  return {
    state,
    online,
    role,
    selected,
    notice,
    task,
    waiting,
    connect,
    notify,
    start,
    stop,
    action,
    login,
    logout,
  };
});
