import type { User, Role } from "../stores/workspace";
export type Task = {
  id: string;
  aircraft: string;
  model: string;
  zone: string;
  title: string;
  assignee: string;
  status: string;
  progress: number;
};
export type RecordItem = {
  id: string;
  taskId: string;
  note: string;
  media: string[];
  status: string;
  feedback: string;
  createdAt: string;
};
export type SharedState = {
  revision: number;
  tasks: Task[];
  records: RecordItem[];
  events: { id: string; text: string; time: string }[];
};
async function json(response: Response) {
  const data = await response.json();
  if (!response.ok) throw Error(data.error || "요청을 처리하지 못했습니다.");
  return data;
}
export const api = {
  me: (): Promise<{ user: User | null }> => fetch("/api/auth/me").then(json),
  login: (
    username: string,
    password: string,
    role: Role,
  ): Promise<{ user: User }> =>
    fetch("/api/auth/login", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ username, password, role }),
    }).then(json),
  logout: () => fetch("/api/auth/logout", { method: "POST" }).then(json),
  action: (body: object): Promise<SharedState> =>
    fetch("/api/actions", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    }).then(json),
  upload: (blob: Blob): Promise<{ url: string }> =>
    fetch("/api/media", {
      method: "POST",
      headers: { "Content-Type": blob.type.split(";")[0] },
      body: blob,
    }).then(json),
  connect: (): Promise<{ secure: boolean; cloud: boolean; urls: string[] }> =>
    fetch("/api/connect").then(json),
};
