<script setup>
import { computed } from 'vue'

const props = defineProps({
  questions: { type: Array, required: true },
  types: { type: Object, required: true },
  current: { type: Number, default: null },
  student: Boolean
})
const emit = defineEmits(['jump'])

function answered(question) {
  switch (question.kind) {
    case 'SINGLE': return question.choice != null
    case 'MULTI': return Number(question.choice) > 0
    default: return Boolean(question.answer_text?.trim())
  }
}

const numbered = computed(() => props.questions.map((question, index) => ({
  id: question.id,
  kind: question.kind,
  number: index + 1,
  answered: props.student && answered(question)
})))
const groups = computed(() => Object.entries(props.types)
  .map(([kind, name]) => ({ kind, name, items: numbered.value.filter(item => item.kind === kind) }))
  .filter(group => group.items.length))
const answeredCount = computed(() => numbered.value.filter(item => item.answered).length)
</script>

<template>
  <aside class="panel question-navigator" aria-label="题号导航">
    <div class="section-head">
      <h2>题号导航</h2>
      <slot></slot>
    </div>
    <p v-if="student" class="muted">已答 {{ answeredCount }} / {{ questions.length }}</p>
    <div v-for="group in groups" :key="group.kind" class="question-group">
      <h3>{{ group.name }}</h3>
      <div class="question-buttons">
        <button v-for="item in group.items" :key="item.id" type="button"
          :class="{ answered: item.answered, current: !student && current === item.id }"
          :aria-current="!student && current === item.id ? 'location' : undefined"
          :aria-label="'第 ' + item.number + ' 题' + (student ? (item.answered ? '，已答' : '，未答') : '')"
          @click="emit('jump', item.id)">{{ item.number }}</button>
      </div>
    </div>
  </aside>
</template>
