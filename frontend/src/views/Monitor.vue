<script setup>
import { onBeforeUnmount, onMounted, ref } from 'vue'

const monitorUrl = import.meta.env.VITE_MONITOR_URL || 'http://localhost:10082/index.html'

const iframeKey = ref(0)
const frameLoading = ref(true)
const slowHint = ref(false)
let slowTimer = null

onMounted(() => {
  startSlowTimer()
})

onBeforeUnmount(() => {
  window.clearTimeout(slowTimer)
})

function handleFrameLoad() {
  window.clearTimeout(slowTimer)
  frameLoading.value = false
  slowHint.value = false
}

function reload() {
  iframeKey.value += 1
  frameLoading.value = true
  slowHint.value = false
  startSlowTimer()
}

function startSlowTimer() {
  window.clearTimeout(slowTimer)
  slowTimer = window.setTimeout(() => {
    if (frameLoading.value) {
      slowHint.value = true
    }
  }, 10000)
}

function openInNewWindow() {
  window.open(monitorUrl, '_blank', 'noopener,noreferrer')
}
</script>

<template>
  <section class="page-shell monitor-page">
    <div class="page-hero page-hero-compact">
      <div>
        <p class="eyebrow">OBSERVABILITY</p>
        <h1>监控中心</h1>
        <p class="page-lead">
          独立部署的 Spring Boot Admin 监控台，通过 iframe 内嵌展示；也可以在新窗口打开获得完整视野。
        </p>
      </div>
      <div class="section-actions">
        <button type="button" class="btn btn-ghost btn-sm" @click="reload">刷新监控</button>
        <button type="button" class="btn btn-primary btn-sm" @click="openInNewWindow">新窗口打开</button>
      </div>
    </div>

    <div class="monitor-meta">
      <span class="monitor-url">{{ monitorUrl }}</span>
      <span class="monitor-hint">若内嵌页面空白，通常是监控服务未启动或浏览器阻止了第三方 iframe，请尝试新窗口打开。</span>
    </div>

    <div class="monitor-frame-wrap">
      <div v-if="frameLoading" class="monitor-loading">
        <span class="spinner"></span>
        <p>正在载入监控中心…</p>
        <p v-if="slowHint" class="muted-text">
          加载时间较长，请确认监控服务已启动（默认 http://localhost:10082）。
        </p>
      </div>
      <iframe
        :key="iframeKey"
        :src="monitorUrl"
        class="monitor-frame"
        title="Ticket System 监控中心"
        @load="handleFrameLoad"
      ></iframe>
    </div>

    <p class="monitor-footnote">
      监控中心地址默认 http://localhost:10082/index.html，可在构建时通过
      <code>VITE_MONITOR_URL</code> 覆盖。
    </p>
  </section>
</template>
