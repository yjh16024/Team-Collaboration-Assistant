<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { ArrowUp, Bell, CalendarDays, CheckCheck, CircleCheckBig, Clock3, FileClock, Inbox, Layers, Plus, RefreshCw, Sparkles } from 'lucide-vue-next'
import { api, type Session, type Reply, type Row } from './api'

const pages = [
  ['chat', '办公助手', Sparkles], ['tasks', '任务', CircleCheckBig],
  ['events', '日程', CalendarDays], ['approvals', '审批', CheckCheck],
  ['notifications', '通知', Inbox], ['reminders', '提醒', Bell], ['audit', '操作记录', FileClock],
] as const
const roles: Record<string,string> = { RM:'普通成员', PM:'项目经理', AM:'审批经理', FIN:'财务', ADM:'管理员' }
const words: Record<string,string> = {
  TODO:'待办', IN_PROGRESS:'进行中', DONE:'已完成', CANCELLED:'已取消', SCHEDULED:'已安排',
  DRAFT:'草稿', SUBMITTED:'已提交', IN_REVIEW:'审批中', APPROVED:'已通过', REJECTED:'已驳回',
  EXPENSE:'报销', LEAVE:'请假', TASK:'任务', EVENT:'日程', APPROVAL:'审批', DELETED:'已删除',
  SUBMIT:'提交', REVIEW:'受理', APPROVE:'通过', REJECT:'驳回', CREATE:'创建', UPDATE:'更新', DELETE:'删除', EDIT:'编辑',
}
const labels: Record<string,string> = {
  id:'编号', objectId:'对象', actor:'操作人', action:'动作', assignee:'负责人', creator:'创建人', participants:'参与者',
  applicant:'申请人', approver:'审批人', category:'类别', priority:'优先级', start_time:'开始', end_time:'结束 / 截止',
  at:'时间', location:'地点', amount:'金额（元）', days:'天数', reason:'事由', comment:'意见', sourceText:'原始指令',
  fromStatus:'原状态', toStatus:'新状态', eventId:'事件', kind:'类型',
}
const session = ref<Session>({ actor:null, members:[], csrf:'', readOnly:false })
const actor = computed(() => session.value.actor)
const section = ref('chat')
const title = computed(() => pages.find(p => p[0] === section.value)?.[1])
const entries = ref<{ mine?:boolean; text:string; rows?:Row[]; outcome?:string }[]>([])
const busy = ref(false)
const error = ref('')
const input = ref('')
const thread = ref<HTMLElement>()
let conversationId = crypto.randomUUID()
const prompts = computed(() => {
  const role = actor.value?.role
  if (role === 'ADM') return ['查看我的通知', '查看操作记录']
  if (role === 'FIN' || role === 'AM') return ['查看我的审批', '查看我的通知']
  return ['我这周有哪些任务', '我明天有什么安排', role === 'PM' ? '给张三创建一个编写接口文档的任务，周五前完成' : '报销300元打车费']
})
const member = (value: string) => session.value.members.find(m => m.id === value)?.name ?? value
function format(key:string, value: unknown): string {
  if (Array.isArray(value)) return value.map(member).join('、')
  const raw = String(value)
  if (['at','start_time','end_time'].includes(key)) return raw.replace('T',' ').slice(0,16)
  if (['actor','assignee','applicant','approver','creator'].includes(key)) return member(raw)
  if (['sourceText','reason','comment','location','id','objectId'].includes(key)) return raw
  return words[raw] ?? raw
}
function reset() {
  section.value = 'chat'
  conversationId = crypto.randomUUID()
  entries.value = []
  input.value = ''
  error.value = ''
}
async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try { await action() }
  catch (e) { error.value = e instanceof Error ? e.message : '请求失败，请重试。' }
  finally {
    busy.value = false
    await nextTick()
    if (thread.value) thread.value.scrollTop = section.value === 'chat' ? thread.value.scrollHeight : 0
  }
}
const post = <T,>(path: string, body:object) => api<T>(path, session.value.csrf, body)
async function refreshSession() {
  const current = await api<Session>('session')
  if (actor.value?.id !== current.actor?.id) reset()
  session.value = current
}
async function login(id:string) {
  await post('demo/login', {id})
  await refreshSession()
  reset()
}
function initialize() {
  return run(async () => {
    await refreshSession()
    if (!actor.value && session.value.members.length) await login('U003')
  })
}
onMounted(initialize)
function switchUser(event:Event) {
  const select = event.target as HTMLSelectElement
  const id = select.value
  select.value = actor.value?.id ?? ''
  run(() => login(id))
}
function toggleMode() {
  run(async () => {
    await post('admin/mode', {readOnly:!session.value.readOnly})
    await refreshSession()
  })
}
const records = ref<Row[]>([])
async function load(page:string) {
  section.value = page
  records.value = []
  if (page !== 'chat') records.value = (await api<Reply>(page)).data?.items ?? []
}
function refresh() {
  run(async () => {
    await refreshSession()
    await load(section.value)
  })
}
function send(text:string) {
  text = text.trim()
  if (!text || !actor.value) return
  run(async () => {
    input.value = ''
    entries.value.push({mine:true, text})
    const reply = await post<Reply>('chat/turns', {conversationId, requestId:crypto.randomUUID(), text})
    const { outcome, data } = reply
    const rows = data?.items ?? data?.conflicts ?? (data?.id ? [data as Row] : [])
    const summary = outcome === 'QUERIED' ? '查到 ' + rows.length + ' 条记录'
      : outcome === 'CONFLICT' ? '以下日程时间重叠。是否继续创建？' : '已执行'
    entries.value.push({text:reply.message ?? summary, rows, outcome})
  })
}
function operations(row:Row): string[] {
  const me = actor.value?.id
  if (!me || session.value.readOnly) return []
  if (section.value === 'tasks' && row.assignee === me) {
    if (row.status === 'TODO') return ['IN_PROGRESS','CANCELLED']
    if (row.status === 'IN_PROGRESS') return ['DONE','CANCELLED']
  }
  if (section.value === 'approvals') {
    if (row.applicant === me && ['DRAFT','REJECTED'].includes(row.status ?? '')) return ['SUBMIT']
    if (row.approver === me && row.status === 'SUBMITTED') return ['REVIEW']
    if (row.approver === me && row.status === 'IN_REVIEW') return ['APPROVE','REJECT']
  }
  return []
}
function act(row:Row, action:string) {
  const isTask = section.value === 'tasks'
  const slots:Record<string,string> = {id:String(row.id), version:String(row.version), [isTask?'status':'action']:action}
  if (action === 'REJECT') {
    const reason = window.prompt('请输入驳回理由')?.trim()
    if (!reason) return
    slots.comment = reason
  } else if (['APPROVE','CANCELLED'].includes(action) && !window.confirm(action === 'APPROVE' ? '确认通过这张申请？' : '确认取消这项任务？')) return
  run(async () => {
    await post('commands', {conversationId:crypto.randomUUID(), requestId:crypto.randomUUID(), intent:isTask?'TASK_UPDATE':'APPROVAL_ACT', slots})
    await load(section.value)
  })
}
const actionLabels:Record<string,string> = {IN_PROGRESS:'开始处理',DONE:'完成任务',CANCELLED:'取消任务'}
const visible = computed(() => section.value === 'chat' ? entries.value : [{text:'', rows:records.value, mine:false, outcome:''}])
</script>

<template>
  <aside>
    <div class="brand"><Layers :size="23"/> 协同工作台</div>
    <nav aria-label="工作区">
      <button v-for="[id,name,icon] in pages" :key="id" :class="{active:section===id}"
        :disabled="busy || !actor" @click="run(() => load(id))"><component :is="icon" :size="18"/>{{ name }}</button>
    </nav>
    <footer><Clock3 :size="15"/> 虚构团队演示</footer>
  </aside>
  <main>
    <header>
      <strong>{{ title }}</strong>
      <button class="plain" title="刷新" aria-label="刷新" :disabled="busy" @click="actor ? refresh() : initialize()"><RefreshCw :size="16"/></button>
      <button v-if="section==='chat'" class="plain" title="新对话" aria-label="新对话" :disabled="busy" @click="reset"><Plus :size="19"/></button>
      <span class="grow"></span>
      <button v-if="actor?.role==='ADM'" :disabled="busy" @click="toggleMode">{{session.readOnly?'恢复写入':'启用只读'}}</button>
      <select v-if="session.members.length" aria-label="切换演示身份" :value="actor?.id" :disabled="busy" @change="switchUser">
        <option v-for="m in session.members" :key="m.id" :value="m.id">{{m.name}} · {{ roles[m.role] }}</option>
      </select>
    </header>
    <div v-if="session.readOnly" class="notice">当前为只读模式，可查询已有记录。</div>
    <div ref="thread" class="thread">
      <section v-if="section==='chat' && !entries.length && actor" class="welcome">
        <div class="spark"><Sparkles :size="27"/></div>
        <h1>{{actor.name}}，今天想处理什么？</h1>
        <p>直接描述任务、日程或审批需求，缺少的信息可以稍后补充。</p>
        <button v-for="suggestion in prompts" :key="suggestion" :disabled="busy" @click="input=suggestion">
          <span>{{suggestion}}</span><ArrowUp class="diagonal" :size="16"/>
        </button>
      </section>
      <section v-if="section!=='chat' && !busy && !records.length && !error" class="empty"><Inbox/>暂无记录</section>
      <section v-for="(entry,index) in visible" :key="index" class="turn" :class="{mine:entry.mine}">
        <div v-if="entry.text" class="message">{{entry.text}}</div>
        <article v-for="row in entry.rows" :key="row.id">
          <div class="heading"><strong>{{ row.title ?? row.content ?? words[String(row.approval_type)] ?? row.id }}</strong>
            <span v-if="row.status" class="badge">{{words[row.status] ?? row.status}}</span>
            <span v-if="row.conflict_flag" class="badge warn">时间冲突</span>
          </div>
          <div class="details">
            <template v-for="(label,key) in labels" :key="key">
              <span v-if="row[key] != null && row[key] !== ''"><small>{{label}}</small>{{format(key,row[key])}}</span>
            </template>
          </div>
          <div v-if="operations(row).length" class="actions">
            <button v-for="op in operations(row)" :key="op" :disabled="busy" @click="act(row,op)">{{actionLabels[op] ?? words[op]}}</button>
          </div>
        </article>
        <div v-if="entry.outcome==='CONFLICT' && index===entries.length-1 && !session.readOnly" class="actions">
          <button :disabled="busy" @click="send('继续创建')">继续创建</button>
          <button :disabled="busy" @click="send('放弃')">放弃</button>
        </div>
      </section>
      <div v-if="busy" class="empty" role="status">正在处理…</div>
    </div>
    <div v-if="error" class="notice" role="alert">{{error}}</div>
    <form v-if="section==='chat'" @submit.prevent="send(input)">
      <input v-model="input" aria-label="办公指令" placeholder="输入一句办公指令…" maxlength="1500" :disabled="!actor || busy">
      <button aria-label="发送" :disabled="busy || !input.trim() || !actor"><ArrowUp :size="20"/></button>
    </form>
  </main>
</template>
