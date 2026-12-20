export type Member = { id: string; name: string; role: string }
export type Session = { actor: Member | null; members: Member[]; readOnly: boolean; csrf: string }
export type Row = {
  id: string | number
  status?: string
  version?: number
  applicant?: string
  assignee?: string
  approver?: string
  [field: string]: unknown
}
export type Reply = {
  outcome: string
  message?: string
  data?: { items?: Row[]; conflicts?: Row[] } & Partial<Row>
}

export async function api<T>(path: string, csrf?: string, body?: object): Promise<T> {
  const response = await fetch('/api/' + path, body ? {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': csrf ?? '' },
    body: JSON.stringify(body),
  } : {})
  const data = await response.json().catch(() => null)
  if (!response.ok || !data) {
    throw new Error(data?.message ?? (response.status === 401 || response.status === 403
      ? '会话已失效或没有权限，请刷新后重试。' : '连接失败，请确认后端已启动。'))
  }
  return data as T
}
