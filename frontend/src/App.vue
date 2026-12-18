<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import QuestionNavigator from './QuestionNavigator.vue'

const user = ref(null)
const ready = ref(false)
const registering = ref(false)
const credentials = reactive({ role: 'STUDENT', username: '', password: '', code: '' })
const error = ref('')
const notice = ref('')
const busy = ref(false)
const page = ref('exams')
const exams = ref([])
const selected = ref(null)
const questions = ref([])
const focusedQuestion = ref(null)
const results = ref([])
const gradeRows = computed(() => teacher.value ? results.value
  : selected.value ? [selected.value] : exams.value.filter(exam => exam.submitted_ms || exam.absent))
const invite = ref(null)
const paper = ref(null)
const countdown = ref(0)
const deadline = ref(0)
const examForm = reactive({ title: '', minutes: 30, opens: '', closes: '', classIds: [] })
const classes = ref([])
const profile = reactive({ username: '', name: '', classId: '' })
const windowForm = reactive({ opens: '', closes: '' })
const review = ref(null)
const marks = reactive({})
const types = { SINGLE: '单选题', MULTI: '多选题', FILL: '填空题', SHORT: '简答题' }
const clock = ref(Date.now())
const dirtyAnswers = new Map()
let writing = null
let imageRead = Promise.resolve()
let autoSubmitAfter = 0
let pendingLocation = false
let navigationNotice = ''
const blankQuestion = () => ({ prompt: '', a: '', b: '', c: '', d: '', correct: 0, points: 10, kind: 'SINGLE', expected: '', images: [] })
const question = reactive(blankQuestion())
const labels = ['A', 'B', 'C', 'D']
const options = ['a', 'b', 'c', 'd']
const teacher = computed(() => user.value?.role === 'TEACHER')
const remaining = computed(() => {
  const minutes = Math.floor(countdown.value / 60)
  return minutes + ':' + String(countdown.value % 60).padStart(2, '0')
})

async function api(path, body) {
  const response = await fetch('/api' + path, body === undefined ? {} : {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body)
  })
  const data = await response.json().catch(() => null)
  if (!response.ok) {
    const problem = new Error(data?.message || '请求失败（' + response.status + '）')
    problem.status = response.status
    throw problem
  }
  return data
}

async function run(action) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await action()
  } catch (problem) {
    error.value = problem.message
  } finally {
    busy.value = false
    if (pendingLocation) {
      pendingLocation = false
      void syncLocation()
    }
  }
}

async function loadExams() {
  exams.value = await api(teacher.value ? '/teacher/exams' : '/student/exams')
}

async function authenticate() {
  if (registering.value) {
    await api('/register', credentials)
    registering.value = false
    notice.value = '注册成功，请登录。'
    return
  }
  user.value = await api('/login', credentials)
  credentials.password = ''
  credentials.code = ''
  await showRoute(currentLocation(), { replace: true, fallback: true })
}

function currentLocation() {
  return window.location.hash.slice(1)
}

function homePath() {
  return teacher.value ? '/teacher/exams' : '/student/exams'
}

function updateLocation(path, replace = false) {
  if (pendingLocation || currentLocation() === path) return
  if (replace) {
    window.history.replaceState(window.history.state, '', '#' + path)
  } else {
    window.history.pushState({ examFrom: currentLocation() }, '', '#' + path)
  }
}

function syncLocation() {
  if (busy.value) {
    pendingLocation = true
    return
  }
  return run(async () => {
    const message = navigationNotice
    navigationNotice = ''
    await showRoute(currentLocation(), { replace: true, fallback: true })
    if (message) notice.value = message
  })
}

function examPath(id, tab) {
  return homePath() + '/' + id + '/' + tab
}

function navigate(destination) {
  const path = destination === 'exams' ? homePath()
    : destination === 'invites' ? '/teacher/invites'
    : destination === 'profile' ? '/student/profile' : '/student/grades'
  return showRoute(path)
}

async function showRoute(requested, { replace = false, fallback = false, start = false } = {}) {
  if (!user.value) return
  await flushDrafts()
  const home = homePath()
  let path = requested
  const sections = teacher.value ? ['/teacher/invites'] : ['/student/grades', '/student/profile']
  if (path !== home && !sections.includes(path)) {
    const match = teacher.value
      ? path.match(/^\/teacher\/exams\/([1-9]\d*)\/(questions|results)(?:\/([1-9]\d*))?$/)
      : path.match(/^\/student\/exams\/([1-9]\d*)\/(paper|grade)$/)
    if (match && (!match[3] || match[2] === 'results')) {
      await loadExams()
      const exam = exams.value.find(item => String(item.id) === match[1])
      if (exam) {
        if (match[2] === 'grade' && (exam.submitted_ms || exam.absent)) {
          selected.value = exam
          paper.value = null
          page.value = 'grades'
          updateLocation(path, replace)
          return
        }
        if (match[2] === 'paper') {
          if (exam.submitted_ms) return showRoute(examPath(exam.id, 'grade'), { replace: true })
          if (start || exam.deadline_ms) {
            const opened = await loadPaper(exam)
            if (!opened) return showRoute(examPath(exam.id, 'grade'), { replace: true })
            updateLocation(path, replace)
            return
          }
        } else if (teacher.value) {
          try {
            await loadTeacherExam(exam, match[2], match[3])
            updateLocation(path, replace)
            return
          } catch (problem) {
            if (!fallback || problem.status !== 404) throw problem
          }
        }
      }
    }
    path = home
    replace = true
  }
  if (path === '/student/profile') {
    await loadClasses()
    const data = await api('/student/profile')
    Object.assign(profile, { username: data.username, name: data.name, classId: data.class_id || '' })
    page.value = 'profile'
  } else if (path === '/teacher/invites') {
    page.value = 'invites'
  } else {
    if (teacher.value) await loadClasses()
    await loadExams()
    page.value = path === '/student/grades' ? 'grades' : 'exams'
  }
  paper.value = null
  selected.value = null
  updateLocation(path, replace)
}

async function logout() {
  await flushDrafts()
  await api('/logout', {})
  user.value = null
  paper.value = null
  invite.value = null
  selected.value = null
  exams.value = []
  results.value = []
  page.value = 'exams'
  updateLocation('/login', true)
}

function openTeacherExam(exam, tab) {
  return showRoute(examPath(exam.id, tab))
}

async function loadTeacherExam(exam, tab, attemptId) {
  await loadClasses()
  const path = examPath(exam.id, tab)
  const data = await api(attemptId ? path + '/' + attemptId : path)
  selected.value = exam
  if (attemptId) {
    review.value = data
    for (const key of Object.keys(marks)) delete marks[key]
    page.value = 'review'
  } else if (tab === 'questions') {
    questions.value = data
    focusedQuestion.value = null
    windowForm.opens = localDateInput(exam.opens_ms)
    windowForm.closes = localDateInput(exam.closes_ms)
    Object.assign(question, blankQuestion())
    page.value = 'questions'
  } else {
    results.value = data
    page.value = 'results'
  }
}

async function loadClasses() {
  if (!classes.value.length) classes.value = await api('/classes')
}

async function saveProfile() {
  await api('/student/profile', { name: profile.name, classId: profile.classId })
  notice.value = '个人资料已保存。'
}

function classLabel(exam) {
  return classes.value.filter(item => exam.class_ids?.includes(item.id)).map(item => item.name).join('、')
}

async function createExam() {
  const created = await api('/teacher/exams', { title: examForm.title, minutes: examForm.minutes, classIds: examForm.classIds, ...windowData(examForm) })
  examForm.title = ''
  examForm.opens = ''
  examForm.closes = ''
  examForm.classIds = []
  await showRoute(examPath(created.id, 'questions'))
}

function jumpToQuestion(id) {
  if (page.value === 'questions') focusedQuestion.value = id
  const target = document.getElementById('question-' + id)
  if (!target) return
  target.focus({ preventScroll: true })
  target.scrollIntoView({ block: 'start' })
}

async function deleteDraft(exam) {
  if (!window.confirm('确定删除草稿「' + exam.title + '」？')) return
  await api('/teacher/exams/' + exam.id + '/delete-draft', {})
  if (page.value === 'questions') {
    await returnTo(homePath(), '草稿已删除。')
  } else {
    await loadExams()
    notice.value = '草稿已删除。'
  }
}

async function addQuestion() {
  const path = '/teacher/exams/' + selected.value.id + '/questions'
  await imageRead
  await api(path, question)
  questions.value = await api(path)
  Object.assign(question, blankQuestion())
  notice.value = '题目已添加。'
}

async function publishExam() {
  if (selected.value.opens_ms != null && !(windowForm.opens && windowForm.closes)) {
    throw new Error('这份试卷已设置开放时间，请填写开始时间和截止时间。')
  }
  if (!window.confirm('发布后，学生可在开放时间内参加，题目和开放时间将锁定。确定发布？')) return
  await api('/teacher/exams/' + selected.value.id + '/publish', windowData(windowForm))
  await returnTo(homePath(), '试卷已发布。')
}

function confirmStart(exam) {
  if (exam.deadline_ms || window.confirm('开始后立即计时。确定开始考试？')) {
    return showRoute(examPath(exam.id, 'paper'), { start: true })
  }
}

async function loadPaper(exam) {
  const data = await api('/student/exams/' + exam.id + '/start', {})
  if (data.submitted_ms) return false
  dirtyAnswers.clear()
  autoSubmitAfter = 0
  paper.value = data
  deadline.value = performance.now() + data.deadline_ms - data.server_ms
  countdown.value = Math.max(0, Math.ceil((deadline.value - performance.now()) / 1000))
  page.value = 'paper'
  return true
}

async function saveAnswer(item, choice) {
  await api('/student/exams/' + paper.value.exam + '/answer', { question: item.id, choice })
  item.choice = choice
}

function updateDraft(item, value) {
  item.answer_text = value
  dirtyAnswers.set(item.id, value)
}

async function flushDrafts() {
  if (writing) await writing
  if (!paper.value || performance.now() >= deadline.value) {
    dirtyAnswers.clear()
    return
  }
  const exam = paper.value.exam
  writing = (async () => {
    for (const [question, text] of [...dirtyAnswers]) {
      if (performance.now() >= deadline.value) break
      await api('/student/exams/' + exam + '/answer', { question, text })
      if (dirtyAnswers.get(question) === text) dirtyAnswers.delete(question)
    }
  })()
  try {
    await writing
  } finally {
    writing = null
  }
}

async function submit() {
  await flushDrafts()
  const id = paper.value.exam
  const result = await api('/student/exams/' + id + '/submit', {})
  await showRoute(examPath(id, 'grade'), { replace: true })
  notice.value = result.score == null ? '已交卷，等待老师批阅。' : '已交卷，成绩已生成。'
}

function confirmSubmit() {
  if (window.confirm('交卷后不能修改答案，确定提交？')) return submit()
}

function localDateInput(value) {
  if (value == null) return ''
  const date = new Date(value)
  return new Date(value - date.getTimezoneOffset() * 60000).toISOString().slice(0, 16)
}

function windowData(form) {
  return {
    opensMs: form.opens ? new Date(form.opens).getTime() : null,
    closesMs: form.closes ? new Date(form.closes).getTime() : null
  }
}

function choiceQuestion(kind) {
  return kind === 'SINGLE' || kind === 'MULTI'
}

function chosen(mask, index) {
  return Boolean((mask ?? 0) & (1 << index))
}

function toggleChoice(mask, index) {
  return (mask ?? 0) ^ (1 << index)
}

function choiceText(item, answer) {
  if (answer == null || (item.kind === 'MULTI' && answer === 0)) return '未作答'
  return options
    .map((key, index) => ({ key, index }))
    .filter(({ index }) => item.kind === 'MULTI' ? chosen(answer, index) : answer === index)
    .map(({ key, index }) => labels[index] + '. ' + item[key])
    .join('；')
}

function windowLabel(exam) {
  if (exam.opens_ms == null) return ''
  return dateText(exam.opens_ms) + ' 至 ' + dateText(exam.closes_ms)
}

function blocked(exam) {
  if (exam.absent) return '开放时间已结束'
  if (exam.opens_ms != null && clock.value < exam.opens_ms) return '未到开放时间'
  if (exam.closes_ms != null && clock.value >= exam.closes_ms) return '开放时间已结束'
  return ''
}

function dateText(value) {
  return new Date(value).toLocaleString()
}

function imageList(value) {
  return value ? value.split('\n') : []
}

function pasteImage(event) {
  const files = Array.from(event.clipboardData?.files || []).filter(file => file.type.startsWith('image/'))
  if (!files.length) return
  event.preventDefault()
  imageRead = imageRead.then(async () => {
    for (const file of files) {
      if (question.images.length >= 3) {
        error.value = '每题最多 3 张图片。'
        break
      }
      if (!['image/png', 'image/jpeg', 'image/webp', 'image/gif'].includes(file.type) || file.size > 1048576) {
        error.value = '请粘贴不超过 1 MB 的 PNG、JPEG、WebP 或 GIF。'
        continue
      }
      const source = await new Promise((resolve, reject) => {
        const reader = new FileReader()
        reader.onload = () => resolve(reader.result)
        reader.onerror = () => reject(new Error('图片读取失败。'))
        reader.readAsDataURL(file)
      })
      question.images.push(source)
    }
  }).catch(problem => { error.value = problem.message })
}

function openReview(row) {
  return showRoute(examPath(selected.value.id, 'results') + '/' + row.id)
}

async function returnTo(path, message = '') {
  if (window.history.state?.examFrom === path) {
    navigationNotice = message
    window.history.back()
    return
  }
  await showRoute(path, { replace: true })
  if (message) notice.value = message
}

function returnToResults() {
  return returnTo(examPath(selected.value.id, 'results'))
}

async function releaseGrade() {
  if (!window.confirm('提交后学生即可查看总成绩，确定发布？')) return
  const id = review.value.id
  await api('/teacher/exams/' + selected.value.id + '/results/' + id, marks)
  await returnTo(examPath(selected.value.id, 'results'), '总成绩已发布。')
}

let timer
onMounted(async () => {
  try {
    user.value = await api('/me')
  } catch {
    // A fresh browser has no session.
  }
  ready.value = true
  window.addEventListener('popstate', syncLocation)
  if (user.value) await syncLocation()
  timer = window.setInterval(() => {
    clock.value = Date.now()
    if (!paper.value || page.value !== 'paper') return
    countdown.value = Math.max(0, Math.ceil((deadline.value - performance.now()) / 1000))
    if (countdown.value === 0 && !busy.value && Date.now() >= autoSubmitAfter) {
      autoSubmitAfter = Date.now() + 2500
      void run(submit)
    } else if (countdown.value > 0 && dirtyAnswers.size && !writing && !busy.value) {
      void flushDrafts().catch(problem => { error.value = problem.message })
    }
  }, 700)
})
onUnmounted(() => {
  window.clearInterval(timer)
  window.removeEventListener('popstate', syncLocation)
})
</script>

<template>
  <header class="top">
    <div class="top-inner">
      <strong>奥斯卡在线考试系统</strong>
      <div v-if="user" class="identity">
        <span>{{ teacher ? '老师端' : '学生端' }} · {{ user.username }}</span>
        <button class="secondary" :disabled="busy" @click="run(logout)">退出</button>
      </div>
    </div>
  </header>
  <main v-if="ready" :class="{auth: !user}">
    <p v-if="error" class="message error" role="alert">{{ error }}</p>
    <p v-if="notice" class="message success" role="status">{{ notice }}</p>

    <section v-if="!user" class="panel login">
      <h1>{{ registering ? '注册账号' : '登录考试系统' }}</h1>
      <div class="role-tabs" aria-label="身份">
        <button v-for="role in ['STUDENT', 'TEACHER']" :key="role" :class="{active: credentials.role === role}"
          :aria-pressed="credentials.role === role" :disabled="busy" @click="credentials.role = role; error = ''">
          {{ role === 'STUDENT' ? '学生' : '老师' }}
        </button>
      </div>
      <form @submit.prevent="run(authenticate)">
        <label>用户名<input v-model.trim="credentials.username" required maxlength="64" autocomplete="username"></label>
        <label>密码<input v-model="credentials.password" required type="password" minlength="8" maxlength="128"
          :autocomplete="registering ? 'new-password' : 'current-password'"></label>
        <label v-if="registering && credentials.role === 'TEACHER'">
          老师注册码<input v-model.trim="credentials.code" required minlength="32" maxlength="32" autocomplete="off">
        </label>
        <button :disabled="busy">{{ registering ? '注册' : '登录' }}</button>
      </form>
      <button class="text-button" :disabled="busy" @click="registering = !registering; error = ''; notice = ''">
        {{ registering ? '返回登录' : '注册账号' }}
      </button>
    </section>

    <template v-else>
      <nav aria-label="功能导航">
        <button :class="{active: page === 'exams' || (!teacher && page === 'paper')}"
          :disabled="busy" @click="run(() => navigate('exams'))">{{ teacher ? '首页' : '可参加考试' }}</button>
        <button v-if="teacher" :class="{active: page === 'invites'}" :disabled="busy"
          @click="run(() => navigate('invites'))">老师注册码</button>
        <button v-else :class="{active: page === 'grades' && !selected}" :disabled="busy"
          @click="run(() => navigate('grades'))">我的成绩</button>
        <button v-if="!teacher" :class="{active: page === 'profile'}" :disabled="busy"
          @click="run(() => navigate('profile'))">个人资料</button>
      </nav>

      <section v-if="page === 'profile'" class="panel">
        <h1>个人资料</h1>
        <form @submit.prevent="run(saveProfile)">
          <label>账号<input :value="profile.username" readonly></label>
          <label>姓名<input v-model.trim="profile.name" required maxlength="60" autocomplete="name"></label>
          <label>班级
            <select v-model="profile.classId" required>
              <option disabled value="">请选择班级</option>
              <option v-for="item in classes" :key="item.id" :value="item.id">{{ item.name }}</option>
            </select>
          </label>
          <button :disabled="busy">保存资料</button>
        </form>
      </section>

      <section v-if="page === 'invites'" class="panel">
        <h1>老师注册码</h1>
        <p>注册码有效期为 24 小时，每个注册码可注册一个老师账号。</p>
        <button :disabled="busy" @click="run(async () => invite = await api('/teacher/invites', {}))">生成注册码</button>
        <div v-if="invite" class="invite">
          <label>注册码<input :value="invite.code" readonly @focus="$event.target.select()"></label>
          <small>有效期至 {{ dateText(invite.expires) }}</small>
        </div>
      </section>

      <template v-if="page === 'exams'">
        <section v-if="teacher" class="panel">
          <h1>创建试卷</h1>
          <form @submit.prevent="run(createExam)">
            <label>试卷名称<input v-model.trim="examForm.title" required maxlength="120"></label>
            <label>时长（分钟）<input v-model.number="examForm.minutes" type="number" min="1" max="480" required></label>
            <div class="form-grid">
              <label>开放时间<input v-model="examForm.opens" type="datetime-local" :required="!!examForm.closes"></label>
              <label>截止时间<input v-model="examForm.closes" type="datetime-local" :required="!!examForm.opens"></label>
            </div>
            <small>按浏览器当地时间填写。到达截止时间时，即使个人答题时间未用完也会自动交卷。</small>
            <fieldset>
              <legend>考试班级（可多选）</legend>
              <div class="class-options">
                <label v-for="item in classes" :key="item.id" class="choice">
                  <input v-model="examForm.classIds" type="checkbox" :value="item.id">{{ item.name }}
                </label>
              </div>
            </fieldset>
            <button :disabled="busy || !examForm.classIds.length">创建</button>
          </form>
        </section>
        <section class="panel">
          <h1>{{ teacher ? '我的试卷' : '可参加考试' }}</h1>
          <p v-if="!exams.length" class="muted">{{ teacher ? '还没有试卷。' : '暂时没有已发布的试卷。' }}</p>
          <article v-for="exam in exams" :key="exam.id" class="row">
            <div>
              <h2>{{ exam.title }}</h2>
              <small>{{ exam.minutes }} 分钟
                <template v-if="teacher"> · {{ exam.question_count }} 道题 · {{ exam.published ? '已发布' : '草稿' }}</template>
                <template v-else-if="exam.submitted_ms"> · 已交卷</template>
              </small>
              <small v-if="exam.opens_ms != null" class="availability">{{ windowLabel(exam) }}</small>
              <small v-if="teacher" class="availability">考试班级：{{ classLabel(exam) || '所有班级' }}</small>
            </div>
            <div class="actions">
              <template v-if="teacher">
                <button :disabled="busy" @click="run(() => openTeacherExam(exam, 'questions'))">{{ exam.published ? '查看题目' : '出题' }}</button>
                <button class="secondary" :disabled="busy"
                  @click="run(() => openTeacherExam(exam, 'results'))">成绩</button>
                <button v-if="!exam.published" class="danger" :disabled="busy" @click="run(() => deleteDraft(exam))">删除草稿</button>
              </template>
              <button v-else-if="exam.submitted_ms" :disabled="busy" @click="run(() => showRoute(examPath(exam.id, 'grade')))">查看成绩</button>
              <button v-else :disabled="busy || !!blocked(exam)" @click="run(() => confirmStart(exam))">{{ blocked(exam) || (exam.deadline_ms ? '继续答题' : '开始考试') }}</button>
            </div>
          </article>
        </section>
      </template>

      <div v-if="page === 'questions'" :class="{ 'question-layout': questions.length }">
        <div class="question-content">
          <section class="panel">
            <div class="section-head">
              <h1>{{ selected.title }}</h1>
              <button v-if="!selected.published" class="danger" :disabled="busy"
                @click="run(() => deleteDraft(selected))">删除草稿</button>
            </div>
            <p class="muted">考试班级：{{ classLabel(selected) || '所有班级' }}</p>
            <form v-if="!selected.published" class="window-form" @submit.prevent="run(publishExam)">
              <div class="form-grid">
                <label>开放时间<input v-model="windowForm.opens" type="datetime-local" :required="!!windowForm.closes"></label>
                <label>截止时间<input v-model="windowForm.closes" type="datetime-local" :required="!!windowForm.opens"></label>
              </div>
              <button :disabled="busy || !questions.length">发布试卷</button>
            </form>
            <p v-else-if="selected.opens_ms != null" class="muted">{{ windowLabel(selected) }}</p>
            <p v-if="!questions.length" class="muted">还没有题目。</p>
            <article v-for="(item, index) in questions" :id="'question-' + item.id" :key="item.id"
              class="row question-anchor" tabindex="-1" @click="focusedQuestion = item.id">
              <div>
                <h2>{{ index + 1 }}. {{ item.prompt || types[item.kind] }}</h2>
                <small>{{ types[item.kind] }} · {{ item.points }} 分</small>
                <img v-for="(url, i) in imageList(item.images)" :key="i" :src="url" class="question-image" alt="题干配图">
                <p v-if="choiceQuestion(item.kind)">正确答案 {{ choiceText(item, item.correct) }}</p>
                <p v-if="item.kind === 'FILL'" class="answer-text">参考答案 {{ item.expected_text }}</p>
                <ul v-if="choiceQuestion(item.kind)" class="option-list"><li v-for="(key, index) in options" :key="key">{{ labels[index] }}. {{ item[key] }}</li></ul>
              </div>
            </article>
          </section>
          <section v-if="!selected.published" class="panel">
            <h2>添加题目</h2>
            <form @submit.prevent="run(addQuestion)">
              <label>题型
                <select v-model="question.kind" @change="question.correct = 0"><option v-for="(name, kind) in types" :key="kind" :value="kind">{{ name }}</option></select>
              </label>
              <label>题干<textarea v-model.trim="question.prompt" maxlength="1000" @paste="pasteImage"
                placeholder="输入题干，或在这里粘贴截图"></textarea></label>
              <div v-for="(url, i) in question.images" :key="i" class="attachment">
                <img :src="url" class="question-image" alt="待添加的题干配图">
                <button type="button" class="secondary" @click="question.images.splice(i, 1)">移除图片 {{ i + 1 }}</button>
              </div>
              <div v-if="choiceQuestion(question.kind)" class="form-grid">
                <label v-for="(key, index) in options" :key="key">选项 {{ labels[index] }}
                  <input v-model.trim="question[key]" required maxlength="300">
                </label>
                <label v-if="question.kind === 'SINGLE'">正确选项<select v-model="question.correct"><option v-for="(label, index) in labels" :key="label" :value="index">{{ label }}</option></select></label>
              </div>
              <fieldset v-if="question.kind === 'MULTI'">
                <legend>正确选项（至少选两项）</legend>
                <label v-for="(label, index) in labels" :key="label" class="choice">
                  <input type="checkbox" :checked="chosen(question.correct, index)"
                    @change="question.correct = toggleChoice(question.correct, index)">
                  {{ label }}
                </label>
              </fieldset>
              <label v-if="question.kind === 'FILL'">可接受的答案<textarea v-model.trim="question.expected" required
                maxlength="2000" placeholder="每行填写一个可接受的答案"></textarea></label>
              <label>分值<input v-model.number="question.points" required type="number" min="1" max="100"></label>
              <button :disabled="busy">添加题目</button>
            </form>
          </section>
        </div>
        <QuestionNavigator v-if="questions.length" :questions="questions" :types="types"
          :current="focusedQuestion" @jump="jumpToQuestion" />
      </div>

      <div v-if="page === 'paper'" class="question-layout">
        <section class="panel question-content">
          <h1>{{ paper.title }}</h1>
          <p class="muted">答案自动保存，计时结束时系统自动交卷。</p>
          <fieldset v-for="(item, index) in paper.questions" :id="'question-' + item.id" :key="item.id"
            class="question-anchor" tabindex="-1" :disabled="busy || countdown === 0">
            <legend>{{ index + 1 }}. {{ item.prompt }}（{{ types[item.kind] }} · {{ item.points }} 分）</legend>
            <img v-for="(url, i) in imageList(item.images)" :key="i" :src="url" class="question-image" alt="题干配图">
            <template v-if="item.kind === 'SINGLE'">
            <label v-for="(key, option) in options" :key="key" class="choice">
              <input type="radio" :name="'question-' + item.id" :checked="item.choice === option"
                @click.prevent="run(() => saveAnswer(item, option))">
              {{ labels[option] }}. {{ item[key] }}
            </label>
            </template>
            <template v-else-if="item.kind === 'MULTI'">
              <label v-for="(key, option) in options" :key="key" class="choice">
                <input type="checkbox" :checked="chosen(item.choice, option)"
                  @click.prevent="run(() => saveAnswer(item, toggleChoice(item.choice, option)))">
                {{ labels[option] }}. {{ item[key] }}
              </label>
            </template>
            <label v-else>作答<textarea :value="item.answer_text || ''" maxlength="4000"
              :rows="item.kind === 'FILL' ? 2 : 5" @input="updateDraft(item, $event.target.value)"></textarea></label>
          </fieldset>
          <button :disabled="busy" @click="run(confirmSubmit)">交卷</button>
        </section>
        <QuestionNavigator :questions="paper.questions" :types="types" student @jump="jumpToQuestion">
          <span class="timer">剩余 {{ remaining }}</span>
        </QuestionNavigator>
      </div>

      <section v-if="page === 'review'" class="panel">
        <div class="section-head">
          <h1>{{ review.student_name || review.username }} · 学生答卷</h1>
          <button class="secondary" :disabled="busy" @click="run(returnToResults)">返回成绩</button>
        </div>
        <p>{{ review.score == null ? '待批阅' : '总成绩 ' + review.score + ' / ' + review.total }}</p>
        <form @submit.prevent="run(releaseGrade)">
          <fieldset v-for="(item, index) in review.questions" :key="item.id">
            <legend>{{ index + 1 }}. {{ item.prompt }}（{{ types[item.kind] }} · {{ item.points }} 分）</legend>
            <img v-for="(url, i) in imageList(item.images)" :key="i" :src="url" class="question-image" alt="题干配图">
            <template v-if="choiceQuestion(item.kind)">
              <p>学生答案 {{ choiceText(item, item.choice) }}</p>
              <p>正确答案 {{ choiceText(item, item.correct) }}</p>
            </template>
            <template v-else>
              <p class="answer-text">学生答案 {{ item.answer_text || '未作答' }}</p>
              <p v-if="item.kind === 'FILL'" class="answer-text">参考答案 {{ item.expected_text }}</p>
            </template>
            <label v-if="item.kind === 'SHORT' && review.score == null">简答题得分
              <input v-model.number="marks[item.id]" type="number" min="0" :max="item.points" required>
            </label>
            <p v-else>得分 {{ item.awarded == null ? '—' : item.awarded }} / {{ item.points }}</p>
          </fieldset>
          <button v-if="review.score == null" :disabled="busy">提交并发布总成绩</button>
        </form>
      </section>

      <section v-if="page === 'results' || page === 'grades'" class="panel">
        <div class="section-head">
          <h1>{{ selected ? selected.title + ' · 成绩' : '我的成绩' }}</h1>
          <button class="secondary" :disabled="busy" @click="run(() => showRoute(currentLocation()))">刷新</button>
        </div>
        <div class="table-wrap">
          <table>
            <thead><tr><th>{{ teacher ? '学生' : '试卷' }}</th><th v-if="teacher">班级</th><th>得分</th><th>交卷时间</th><th v-if="teacher">答卷</th></tr></thead>
            <tbody>
              <tr v-for="row in gradeRows" :key="row.username || row.id">
                <td>{{ row.student_name || row.username || row.title }}</td>
<td v-if="teacher">{{ row.class_name || '—' }}</td>
                <td>
                  <template v-if="row.absent">0 分 · 缺考</template>
                  <template v-else>{{ row.score == null ? '待批阅' : row.score + ' / ' + row.total }}</template>
                </td>
                <td>{{ row.absent ? '—' : dateText(row.submitted_ms) }}</td>
                <td v-if="teacher"><button v-if="!row.absent" class="secondary" :disabled="busy" @click="run(() => openReview(row))">{{ row.score == null ? '批阅' : '查看答卷' }}</button><span v-else>—</span></td>
              </tr>
            </tbody>
          </table>
          <p v-if="!gradeRows.length" class="muted">暂无成绩。</p>
        </div>
      </section>
    </template>
  </main>
</template>
