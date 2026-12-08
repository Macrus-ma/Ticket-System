<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { baseDataApi } from '../api/baseData'
import { describeRequestError } from '../api/http'
import { programApi } from '../api/program'
import { formatDate, formatPriceRange } from '../utils/format'

const route = useRoute()

const programs = ref([])
const cities = ref([])
const categories = ref([])
const loading = ref(false)
const errorMessage = ref('')
const filterWarning = ref('')
const noticeMessage = ref('')

const filters = reactive({
  cityId: '',
  categoryId: '',
  keyword: '',
  sort: 'showTime'
})

const pageInfo = reactive({
  page: 1,
  size: 12,
  total: 0
})

const totalPages = computed(() => Math.max(1, Math.ceil(pageInfo.total / pageInfo.size)))
const hasPagination = computed(() => pageInfo.total > pageInfo.size)
const visiblePages = computed(() => {
  const total = totalPages.value
  const current = pageInfo.page
  const windowSize = 5
  let start = Math.max(1, current - Math.floor(windowSize / 2))
  let end = Math.min(total, start + windowSize - 1)
  start = Math.max(1, end - windowSize + 1)
  const pages = []
  for (let page = start; page <= end; page += 1) {
    pages.push(page)
  }
  return pages
})

onMounted(() => {
  if (route.query.notice === 'forbidden') {
    noticeMessage.value = '当前账号没有管理员权限，已返回演出列表。'
  }
  loadFilterOptions()
  loadPrograms()
})

async function loadFilterOptions() {
  const [cityResult, categoryResult] = await Promise.allSettled([
    baseDataApi.listCities(),
    programApi.listProgramCategories()
  ])

  const warnings = []
  if (cityResult.status === 'fulfilled') {
    cities.value = Array.isArray(cityResult.value) ? cityResult.value : []
  } else {
    warnings.push('城市列表加载失败，暂时无法按城市筛选')
  }

  if (categoryResult.status === 'fulfilled') {
    categories.value = Array.isArray(categoryResult.value) ? categoryResult.value : []
  } else {
    warnings.push('分类列表加载失败，暂时无法按分类筛选')
  }

  filterWarning.value = warnings.length ? `${warnings.join('；')}，可直接用关键词搜索。` : ''
}

async function loadPrograms() {
  loading.value = true
  errorMessage.value = ''
  try {
    const data = await programApi.listPrograms({
      page: pageInfo.page,
      size: pageInfo.size,
      sort: filters.sort,
      cityId: filters.cityId || undefined,
      categoryId: filters.categoryId || undefined,
      keyword: filters.keyword.trim() || undefined
    })
    programs.value = Array.isArray(data?.records) ? data.records : []
    pageInfo.total = Number(data?.total) || 0
    pageInfo.page = Number(data?.page) || pageInfo.page
  } catch (error) {
    programs.value = []
    pageInfo.total = 0
    errorMessage.value = describeRequestError(
      error,
      '演出列表加载失败，请确认节目服务与网关已启动。'
    )
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  pageInfo.page = 1
  loadPrograms()
}

function resetFilters() {
  filters.cityId = ''
  filters.categoryId = ''
  filters.keyword = ''
  filters.sort = 'showTime'
  pageInfo.page = 1
  loadPrograms()
}

function goToPage(page) {
  if (page < 1 || page > totalPages.value || page === pageInfo.page || loading.value) {
    return
  }
  pageInfo.page = page
  loadPrograms()
}

function onPosterError(event) {
  // 海报多为外部地址，失效时保留渐变底与首字占位，不把破图图标露给用户。
  event.currentTarget.hidden = true
}

function posterFallbackText(program) {
  return (program?.title || '演').trim().slice(0, 1)
}

function cityLabel(program) {
  return program.cityName || cities.value.find((city) => String(city.id) === String(program.areaId))?.name || '城市待定'
}
</script>

<template>
  <section class="page-shell">
    <div class="page-hero">
      <div>
        <p class="eyebrow">DISCOVER LIVE</p>
        <h1>发现下一场心动</h1>
        <p class="page-lead">按城市、分类或关键词找到想看的演出，实时余票与座位状态一目了然。</p>
      </div>
      <div class="hero-stat-card">
        <span class="hero-stat-label">当前结果</span>
        <strong>{{ pageInfo.total }}</strong>
        <span class="hero-stat-unit">场演出</span>
        <span class="hero-stat-hint">支持实时搜索与分页</span>
      </div>
    </div>

    <div v-if="noticeMessage" class="alert alert-warning" role="status">
      <span class="alert-mark">!</span>
      <span>{{ noticeMessage }}</span>
      <button type="button" class="alert-close" aria-label="关闭提示" @click="noticeMessage = ''">×</button>
    </div>
    <div v-if="filterWarning" class="alert alert-info" role="status">
      <span class="alert-mark">i</span>
      <span>{{ filterWarning }}</span>
    </div>

    <form class="filter-bar" @submit.prevent="applyFilters">
      <label class="field field-compact">
        <span>城市</span>
        <select v-model="filters.cityId">
          <option value="">全部城市</option>
          <option v-for="city in cities" :key="city.id" :value="city.id">{{ city.name }}</option>
        </select>
      </label>

      <label class="field field-compact">
        <span>分类</span>
        <select v-model="filters.categoryId">
          <option value="">全部分类</option>
          <option v-for="category in categories" :key="category.id" :value="category.id">
            {{ category.name }}
          </option>
        </select>
      </label>

      <label class="field field-grow">
        <span>关键词</span>
        <input
          v-model="filters.keyword"
          type="search"
          placeholder="搜索演出名称、场馆或城市"
          maxlength="100"
        />
      </label>

      <label class="field field-compact">
        <span>排序</span>
        <select v-model="filters.sort" @change="applyFilters">
          <option value="showTime">按开演时间</option>
          <option value="priceAsc">价格从低到高</option>
          <option value="priceDesc">价格从高到低</option>
        </select>
      </label>

      <div class="filter-actions">
        <button type="submit" class="btn btn-primary" :disabled="loading">搜索</button>
        <button type="button" class="btn btn-ghost" :disabled="loading" @click="resetFilters">重置</button>
      </div>
    </form>

    <div class="list-toolbar">
      <p>
        <strong>{{ pageInfo.total }}</strong> 场演出
        <span v-if="filters.keyword.trim()">，关键词「{{ filters.keyword.trim() }}」</span>
      </p>
      <button type="button" class="text-action" :disabled="loading" @click="loadPrograms">
        {{ loading ? '刷新中…' : '刷新列表' }}
      </button>
    </div>

    <div v-if="errorMessage" class="state-block state-block-error" role="alert">
      <div class="state-icon">!</div>
      <h2>列表没有加载成功</h2>
      <p>{{ errorMessage }}</p>
      <button type="button" class="btn btn-primary" @click="loadPrograms">重新加载</button>
    </div>

    <div v-else-if="loading" class="program-grid" aria-busy="true" aria-label="正在加载演出">
      <div v-for="index in 6" :key="index" class="program-card skeleton-card">
        <div class="skeleton skeleton-poster"></div>
        <div class="program-card-body">
          <div class="skeleton skeleton-line skeleton-line-short"></div>
          <div class="skeleton skeleton-line"></div>
          <div class="skeleton skeleton-line skeleton-line-medium"></div>
        </div>
      </div>
    </div>

    <div v-else-if="programs.length === 0" class="state-block">
      <div class="state-icon state-icon-muted">∅</div>
      <h2>没有找到匹配的演出</h2>
      <p>试试更换城市、分类，或使用更短的关键词。也可以清空筛选条件重新浏览。</p>
      <button type="button" class="btn btn-primary" @click="resetFilters">清空筛选</button>
    </div>

    <div v-else class="program-grid">
      <RouterLink
        v-for="program in programs"
        :key="program.id"
        class="program-card"
        :to="{ name: 'program-detail', params: { id: program.id } }"
      >
        <div class="program-poster">
          <span class="poster-fallback" aria-hidden="true">{{ posterFallbackText(program) }}</span>
          <img
            v-if="program.posterUrl"
            :src="program.posterUrl"
            :alt="`${program.title} 海报`"
            loading="lazy"
            @error="onPosterError"
          />
          <span v-if="program.status === 2" class="poster-badge poster-badge-muted">已停售</span>
          <span class="poster-date">{{ formatDate(program.showTime) }}</span>
        </div>

        <div class="program-card-body">
          <p class="card-kicker">
            {{ cityLabel(program) }}
            <span class="dot-sep">·</span>
            {{ program.categoryName || '演出' }}
          </p>
          <h2>{{ program.title }}</h2>
          <p class="card-subtitle">{{ program.subtitle || program.venueName || '现场见，故事正在发生。' }}</p>

          <div class="card-meta">
            <span class="meta-item">
              <span class="meta-icon" aria-hidden="true">◷</span>
              {{ formatDate(program.showTime) }}
            </span>
            <span class="meta-item">
              <span class="meta-icon" aria-hidden="true">⌖</span>
              {{ program.venueName || '场馆待定' }}
            </span>
          </div>

          <div class="card-footer">
            <span class="price">{{ formatPriceRange(program.minPrice, program.maxPrice) }}</span>
            <span class="detail-hint">查看详情 <span aria-hidden="true">→</span></span>
          </div>
        </div>
      </RouterLink>
    </div>

    <nav v-if="hasPagination" class="pagination" aria-label="演出列表分页">
      <button
        type="button"
        class="page-button"
        :disabled="pageInfo.page <= 1 || loading"
        @click="goToPage(pageInfo.page - 1)"
      >
        上一页
      </button>
      <button
        v-for="page in visiblePages"
        :key="page"
        type="button"
        class="page-button"
        :class="{ active: page === pageInfo.page }"
        :aria-current="page === pageInfo.page ? 'page' : undefined"
        :disabled="loading"
        @click="goToPage(page)"
      >
        {{ page }}
      </button>
      <button
        type="button"
        class="page-button"
        :disabled="pageInfo.page >= totalPages || loading"
        @click="goToPage(pageInfo.page + 1)"
      >
        下一页
      </button>
      <span class="pagination-summary">第 {{ pageInfo.page }} / {{ totalPages }} 页</span>
    </nav>
  </section>
</template>
