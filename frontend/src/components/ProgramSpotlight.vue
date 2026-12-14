<script setup>
import { computed, ref, watch } from 'vue'
import { ArrowRight, AudioLines, CalendarDays, ChevronLeft, ChevronRight, MapPin } from '@lucide/vue'
import ProgramArtwork from './ProgramArtwork.vue'
import { formatDateTime } from '../utils/format'

const props = defineProps({
  programs: { type: Array, required: true },
  query: { type: Object, required: true }
})

// 推荐只取当前结果中的在售节目，独立排序，不改变列表顺序。
const slides = computed(() => {
  const available = props.programs.filter(program => Number(program.status) === 1)
  const concert = available.find(program => /演唱会|音乐节/.test(program.categoryName))
  if (concert) {
    return [concert, ...available.filter(program => program !== concert)].slice(0, 5)
  }
  return available.slice(0, 5)
})
const index = ref(0)
const current = computed(() => slides.value[index.value])
watch(slides, () => { index.value = 0 })

function step(offset) {
  index.value = (index.value + offset + slides.value.length) % slides.value.length
}

let touchStart
function onSwipe(event) {
  const end = event.changedTouches[0]
  const dx = end.clientX - touchStart.clientX
  if (Math.abs(dx) > 48 && Math.abs(dx) > Math.abs(end.clientY - touchStart.clientY)) {
    step(dx < 0 ? 1 : -1)
  }
}
</script>

<template>
  <section
    v-if="current"
    class="spotlight"
    aria-label="精选演出"
    aria-roledescription="轮播"
    @keydown.left.prevent="step(-1)"
    @keydown.right.prevent="step(1)"
    @touchstart.passive="touchStart = $event.touches[0]"
    @touchend.passive="onSwipe"
  >
    <ProgramArtwork :key="current.id" class="spotlight-art" :program="current" featured eager />
    <RouterLink
      class="spotlight-content"
      :to="{ name: 'program-detail', params: { id: current.id }, query }"
    >
      <span class="spotlight-label"><AudioLines :size="20" />精选演出 <b>SPOTLIGHT</b></span>
      <div aria-live="polite" aria-atomic="true">
        <h2 :title="current.title">{{ current.title }}</h2>
        <div class="spotlight-meta">
          <span><CalendarDays :size="17" />{{ current.showTime ? formatDateTime(current.showTime) : '时间待定' }}</span>
          <span><MapPin :size="18" />{{ [current.cityName, current.venueName].filter(Boolean).join(' · ') || '场馆待定' }}</span>
        </div>
      </div>
      <span class="spotlight-action">查看详情 <ArrowRight :size="18" /></span>
    </RouterLink>
    <template v-if="slides.length > 1">
      <div class="slide-dots">
        <button
          v-for="(slide, i) in slides" :key="slide.id" type="button"
          :aria-label="'切换到' + slide.title" :aria-pressed="i === index" @click="index = i"
        ></button>
      </div>
      <div class="slide-controls">
        <button type="button" aria-label="上一场演出" @click="step(-1)"><ChevronLeft :size="20" /></button>
        <button type="button" aria-label="下一场演出" @click="step(1)"><ChevronRight :size="20" /></button>
      </div>
    </template>
  </section>
</template>
