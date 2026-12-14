<script setup>
import '../assets/discovery.css'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { baseDataApi } from '../api/baseData'
import { describeRequestError } from '../api/http'
import { programApi } from '../api/program'
import {
  ArrowDownWideNarrow, ArrowUpRight, Baby, CalendarDays, ChevronDown, Drama,
  LayoutGrid, MapPin, MicVocal, RotateCw, Rows3, Ticket, Trophy
} from '@lucide/vue'
import ProgramSpotlight from '../components/ProgramSpotlight.vue'
import ProgramArtwork from '../components/ProgramArtwork.vue'
import { formatDateTime, formatPriceRange } from '../utils/format'

const route = useRoute()
const router = useRouter()

const compact = ref(false)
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
const categoryOptions = computed(() => [{ id: '', name: '全部演出' }, ...categories.value])
const hasFilters = computed(() => Boolean(
  filters.cityId || filters.categoryId || filters.keyword || filters.sort !== 'showTime'
))

function categoryIcon(category) {
  if (category.id === '') return LayoutGrid
  if (/演唱会|音乐节/.test(category.name)) return MicVocal
  if (/话剧|歌剧|音乐剧/.test(category.name)) return Drama
  if (/儿童|亲子/.test(category.name)) return Baby
  if (/体育|比赛/.test(category.name)) return Trophy
  return Ticket
}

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
  window.scrollTo({ top: 0 })
}

function cityLabel(program) {
  return program.cityName || cities.value.find((city) => String(city.id) === String(program.areaId))?.name || '城市待定'
}
</script>

<template>
  <section class="page-shell discovery">
    <h1 class="sr-only">发现演出</h1>
    <template v-if="!filters.keyword && appliedPage === 1">
      <div v-if="loading" class="skeleton spotlight" aria-hidden="true"></div>
      <ProgramSpotlight v-else :programs="programs" :query="detailQuery" />
    </template>

    <div v-if="noticeMessage" class="alert alert-warning" role="status">
      <span class="alert-mark">!</span>
      <span>{{ noticeMessage }}</span>
      <button type="button" class="alert-close" aria-label="关闭提示" @click="noticeMessage = ''">×</button>
    </div>
    <div v-if="filterWarning" class="alert alert-info" role="status">
      <span class="alert-mark">i</span>
      <span>{{ filterWarning }}</span>
    </div>

    <div class="discovery-tools">
      <div class="genre-options" role="group" aria-label="演出分类">
        <button
          v-for="category in categoryOptions"
          :key="category.id"
          type="button"
          :aria-pressed="filters.categoryId === String(category.id)"
          @click="filters.categoryId = String(category.id); applyFilters()"
        >
          <component :is="categoryIcon(category)" :size="18" />{{ category.name }}
        </button>
      </div>
      <div class="display-options">
        <label class="select-tool">
          <MapPin :size="17" />
          <select id="filter-city" v-model="filters.cityId" aria-label="城市" @change="applyFilters">
            <option value="">全部城市</option>
            <option v-for="city in cities" :key="city.id" :value="String(city.id)">{{ city.name }}</option>
          </select>
          <ChevronDown :size="15" />
        </label>
        <label class="select-tool">
          <ArrowDownWideNarrow :size="18" />
          <select id="filter-sort" v-model="filters.sort" aria-label="排序" @change="applyFilters">
            <option v-for="(label, value) in sortOptions" :key="value" :value="value">{{ label }}</option>
          </select>
          <ChevronDown :size="15" />
        </label>
        <div class="view-switch" role="group" aria-label="显示方式">
          <button type="button" aria-label="卡片视图" :aria-pressed="!compact" @click="compact = false"><LayoutGrid :size="17" /></button>
          <button type="button" aria-label="列表视图" :aria-pressed="compact" @click="compact = true"><Rows3 :size="17" /></button>
        </div>
      </div>
    </div>

    <div v-if="hasFilters" class="filter-summary">
      <span v-if="filters.keyword">“{{ filters.keyword }}”</span>
      <span v-if="!errorMessage" role="status">{{ loading ? '正在查找…' : '共 ' + pageInfo.total + ' 场演出' }}</span>
      <button type="button" class="text-action" @click="resetFilters">重置筛选</button>
      <button v-if="!errorMessage" type="button" class="text-action" :disabled="loading" @click="loadPrograms">
        <RotateCw :size="14" />刷新
      </button>
    </div>
    <h2 id="program-results" class="sr-only">演出列表</h2>
    <div v-if="errorMessage" class="state-block state-block-error" role="alert">
      <h3>演出列表加载失败</h3>
      <p>{{ errorMessage }}</p>
      <button type="button" class="btn btn-primary" @click="loadPrograms">重新加载</button>
    </div>

    <div v-else-if="loading" class="program-grid" :class="{ compact }" aria-busy="true" aria-label="正在加载演出">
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

    <div v-else class="program-grid" :class="{ compact }" aria-labelledby="program-results">
      <RouterLink
        v-for="program in programs"
        :key="program.id"
        class="program-card"
        :to="{ name: 'program-detail', params: { id: program.id }, query: detailQuery }"
      >
        <ProgramArtwork :program="program" class="program-cover">
          <span class="poster-badge">{{ program.categoryName || '演出' }}</span>
        </ProgramArtwork>
        <div class="program-card-body">
          <h3>{{ program.title }}</h3>
          <p v-if="program.subtitle" class="card-subtitle">{{ program.subtitle }}</p>
          <div class="card-meta">
            <p><CalendarDays :size="16" />{{ program.showTime ? formatDateTime(program.showTime) : '时间待定' }}</p>
            <p><MapPin :size="16" />{{ cityLabel(program) }} · {{ program.venueName || '场馆待定' }}</p>
          </div>
          <div class="card-footer">
            <span class="price">{{ formatPriceRange(program.minPrice, program.maxPrice, { compact: true }) }}</span>
            <span v-if="Number(program.status) === 2" class="status-pill tone-muted">已停售</span>
            <span v-else class="detail-hint">查看详情 <ArrowUpRight :size="16" /></span>
          </div>
        </div>
      </RouterLink>
    </div>

    <div v-if="!errorMessage && !hasFilters" class="results-footer">
      <span role="status">{{ loading ? '正在查找…' : '共 ' + pageInfo.total + ' 场演出' }}</span>
      <button type="button" class="text-action" :disabled="loading" @click="loadPrograms"><RotateCw :size="14" />刷新</button>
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
