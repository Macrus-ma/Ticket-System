<script setup>
import { computed, ref } from 'vue'
import concert from '../assets/artwork/concert.webp'
import family from '../assets/artwork/family.webp'
import stage from '../assets/artwork/stage.webp'
import theatre from '../assets/artwork/theatre.webp'

const props = defineProps({
  program: { type: Object, required: true },
  eager: { type: Boolean, default: false }
})

const failedPoster = ref('')
const hasPoster = computed(() => Boolean(
  props.program.posterUrl && props.program.posterUrl !== failedPoster.value
))
const illustration = computed(() => {
  const category = props.program.categoryName || ''
  if (/儿童|亲子/.test(category)) return family
  if (/演唱会|音乐节/.test(category)) return concert
  if (/话剧|歌剧|音乐剧/.test(category)) return theatre
  return stage
})
</script>

<template>
  <div class="program-artwork">
    <img
      v-if="hasPoster"
      :key="program.posterUrl"
      :src="program.posterUrl"
      :alt="eager ? `${program.title} 海报` : ''"
      :loading="eager ? 'eager' : 'lazy'"
      @error="failedPoster = program.posterUrl"
    />
    <template v-else>
      <img :src="illustration" alt="" :loading="eager ? 'eager' : 'lazy'" />
      <span class="artwork-caption">示意图</span>
    </template>
    <slot />
  </div>
</template>
