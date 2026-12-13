<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { baseDataApi } from '../api/baseData'
import { describeRequestError } from '../api/http'
import { programApi } from '../api/program'
import stage from '../assets/artwork/stage.webp'
import ProgramArtwork from '../components/ProgramArtwork.vue'
import { formatDateTime, formatPriceRange } from '../utils/format'

const route = useRoute()
const router = useRouter()

const programs = ref([])
const cities = ref([])
const categories = ref([])
const loading = ref(true)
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

const sortOptions = {
  showTime: '按开演时间',
  priceAsc: '价格从低到高',
  priceDesc: '价格从高到低'
}

const appliedFilters = computed(() => ({
  cityId: readId(route.query.cityId),
  categoryId: readId(route.query.categoryId),
  keyword: typeof route.query.keyword === 'string' ? route.query.keyword.trim().slice(0, 100) : '',
  sort: typeof route.query.sort === 'string' && Object.hasOwn(sortOptions, route.query.sort)
    ? route.query.sort
    : 'showTime'
}))
const appliedPage = computed(() => {
  const page = Number(readId(route.query.page))
  return Number.isSafeInteger(page) && page > 0 && page <= 2147483647 ? page : 1
})
const detailQuery = computed(() => createQuery(appliedFilters.value, appliedPage.value))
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

let requestNumber = 0

onMounted(loadFilterOptions)

watch(() => route.fullPath, () => {
  if (route.name !== 'programs') return
  noticeMessage.value = route.query.notice === 'forbidden'
    ? '当前账号没有管理员权限，已返回演出列表。'
    : ''
  Object.assign(filters, appliedFilters.value)
  pageInfo.page = appliedPage.value
  loadPrograms()
}, { immediate: true })

function readId(value) {
  return typeof value === 'string' && /^\d{1,19}$/.test(value) ? value : ''
}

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
  const currentRequest = ++requestNumber
  const { cityId, categoryId, keyword, sort } = appliedFilters.value
  loading.value = true
  errorMessage.value = ''
  try {
    const data = await programApi.listPrograms({
      page: pageInfo.page,
      size: pageInfo.size,
      sort,
      cityId: cityId || undefined,
      categoryId: categoryId || undefined,
      keyword: keyword || undefined
    })
    if (currentRequest !== requestNumber) return
    programs.value = Array.isArray(data?.records) ? data.records : []
    pageInfo.total = Number(data?.total) || 0
    pageInfo.page = Number(data?.page) || pageInfo.page
  } catch (error) {
    if (currentRequest !== requestNumber) return
    programs.value = []
    pageInfo.total = 0
    errorMessage.value = describeRequestError(
      error,
      '演出列表加载失败，请稍后重试。'
    )
  } finally {
    if (currentRequest === requestNumber) loading.value = false
  }
}

function applyFilters() {
  navigateToResults(createQuery(filters, 1))
}

function resetFilters() {
  Object.assign(filters, { cityId: '', categoryId: '', keyword: '', sort: 'showTime' })
  navigateToResults({})
}

function createQuery({ cityId, categoryId, keyword, sort }, page) {
  return {
    cityId: cityId || undefined,
    categoryId: categoryId || undefined,
    keyword: keyword.trim() || undefined,
    sort: sort !== 'showTime' ? sort : undefined,
    page: page > 1 ? String(page) : undefined
  }
}

function navigateToResults(query) {
  const target = { name: 'programs', query }
  if (router.resolve(target).fullPath === route.fullPath) {
    loadPrograms()
  } else {
    router.push(target)
  }
}

function goToPage(page) {
  if (page < 1 || page > totalPages.value || page === pageInfo.page || loading.value) {
    return
  }
  navigateToResults(createQuery(appliedFilters.value, page))
}

function cityLabel(program) {
  return program.cityName || cities.value.find((city) => String(city.id) === String(program.areaId))?.name || '城市待定'
}
</script>

<template>
  <section class="page-shell">
    <div class="discovery-hero">
      <img :src="stage" alt="" width="1536" height="1024" fetchpriority="high" />
      <div class="discovery-hero-copy">
        <h1>发现现场演出</h1>
        <p>按城市或演出类型查找节目，查看场次和票价。</p>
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

    <form class="filter-bar" role="search" aria-label="搜索演出" @submit.prevent="applyFilters">
      <label class="field field-grow">
        <span>关键词</span>
        <input
          v-model="filters.keyword"
          type="search"
          placeholder="演出、场馆或城市"
          maxlength="100"
        />
      </label>

      <div class="field">
        <label for="filter-city">城市</label>
        <select id="filter-city" v-model="filters.cityId">
          <option value="">全部城市</option>
          <option v-for="city in cities" :key="city.id" :value="String(city.id)">{{ city.name }}</option>
        </select>
      </div>

      <div class="field">
        <label for="filter-category">分类</label>
        <select id="filter-category" v-model="filters.categoryId">
          <option value="">全部分类</option>
          <option v-for="category in categories" :key="category.id" :value="String(category.id)">
            {{ category.name }}
          </option>
        </select>
      </div>

      <div class="field">
        <label for="filter-sort">排序</label>
        <select id="filter-sort" v-model="filters.sort" @change="applyFilters">
          <option v-for="(label, value) in sortOptions" :key="value" :value="value">{{ label }}</option>
        </select>
      </div>

      <div class="filter-actions">
        <button type="submit" class="btn btn-primary" :disabled="loading">搜索</button>
        <button type="button" class="btn btn-ghost" :disabled="loading" @click="resetFilters">重置</button>
      </div>
    </form>

    <div class="list-toolbar">
      <h2 id="program-results">演出列表</h2>
      <div v-if="!errorMessage" class="list-tools">
        <p role="status">
          <template v-if="loading">正在查找…</template>
          <template v-else>
            共 {{ pageInfo.total }} 场
            <span v-if="appliedFilters.keyword"> · “{{ appliedFilters.keyword }}”</span>
          </template>
        </p>
        <button type="button" class="text-action" :disabled="loading" @click="loadPrograms">刷新</button>
      </div>
    </div>

    <div v-if="errorMessage" class="state-block state-block-error" role="alert">
      <h3>演出列表加载失败</h3>
      <p>{{ errorMessage }}</p>
      <button type="button" class="btn btn-primary" @click="loadPrograms">重新加载</button>
    </div>

    <div v-else-if="loading" class="program-grid" aria-busy="true" aria-label="正在加载演出">
      <div v-for="index in 6" :key="index" class="program-card skeleton-card">
        <div class="skeleton program-cover"></div>
        <div class="program-card-body">
          <div class="skeleton skeleton-line skeleton-line-short"></div>
          <div class="skeleton skeleton-line"></div>
          <div class="skeleton skeleton-line skeleton-line-medium"></div>
        </div>
      </div>
    </div>

    <div v-else-if="programs.length === 0" class="state-block">
      <h3>没有找到匹配的演出</h3>
      <p>试试更换城市、分类或关键词。</p>
      <button type="button" class="btn btn-primary" @click="resetFilters">清空筛选</button>
    </div>

    <div v-else class="program-grid" aria-labelledby="program-results">
      <RouterLink
        v-for="program in programs"
        :key="program.id"
        class="program-card"
        :to="{ name: 'program-detail', params: { id: program.id }, query: detailQuery }"
      >
        <ProgramArtwork :program="program" class="program-cover">
          <span v-if="Number(program.status) === 2" class="poster-badge">已停售</span>
        </ProgramArtwork>

        <div class="program-card-body">
          <p class="card-kicker">
            {{ cityLabel(program) }}
            <span class="dot-sep">·</span>
            {{ program.categoryName || '演出' }}
          </p>
          <h3>{{ program.title }}</h3>
          <p v-if="program.subtitle" class="card-subtitle">{{ program.subtitle }}</p>

          <dl class="card-meta">
            <div class="meta-item">
              <dt>开演</dt>
              <dd>{{ program.showTime ? formatDateTime(program.showTime) : '时间待定' }}</dd>
            </div>
            <div class="meta-item">
              <dt>场馆</dt>
              <dd>{{ program.venueName || '场馆待定' }}</dd>
            </div>
          </dl>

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
