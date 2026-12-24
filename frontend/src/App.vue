<template>
    <!-- 桌面端布局 -->
    <el-container v-if="!isMobile" class="app-shell">
        <el-aside width="210px" class="sidebar">
            <div class="brand">
                <el-icon :size="22" color="#3b82f6"><VideoCameraFilled /></el-icon>
                <span>JavSpy</span>
            </div>
            <el-menu router :default-active="$route.path" class="side-menu">
                <el-menu-item index="/">
                    <el-icon><Collection /></el-icon>
                    <span>影片库</span>
                </el-menu-item>
                <el-menu-item index="/newest">
                    <el-icon><Clock /></el-icon>
                    <span>最新入库</span>
                </el-menu-item>
                <el-menu-item index="/star">
                    <el-icon><User /></el-icon>
                    <span>演员搜索</span>
                </el-menu-item>
                <el-menu-item index="/scrape">
                    <el-icon><MagicStick /></el-icon>
                    <span>刮削中心</span>
                </el-menu-item>
                <el-menu-item index="/emby-duplicate">
                    <el-icon><CopyDocument /></el-icon>
                    <span>Emby 去重</span>
                </el-menu-item>
                <el-menu-item index="/pan115">
                    <el-icon><Setting /></el-icon>
                    <span>115 配置</span>
                </el-menu-item>
            </el-menu>
            <div class="sidebar-footer">
                <div class="emby-box">
                    <el-button link type="info" :loading="embySyncing" @click="onEmbySync">
                        <el-icon style="margin-right: 4px"><Monitor /></el-icon>
                        {{ embySyncing ? '同步中...' : '同步 Emby' }}
                    </el-button>
                    <div class="emby-text" :title="embyText">{{ embyText }}</div>
                </div>
                <div class="emby-box">
                    <el-button link type="info" :loading="starSyncing" @click="onStarSync">
                        <el-icon style="margin-right: 4px"><UserFilled /></el-icon>
                        {{ starSyncing ? '同步中...' : '同步演员' }}
                    </el-button>
                    <div class="emby-text" :title="starSyncText">{{ starSyncText }}</div>
                </div>
                <el-button link type="info" @click="onPing" :loading="pinging">
                    <el-icon style="margin-right: 4px"><Connection /></el-icon>
                    {{ pingText }}
                </el-button>
            </div>
        </el-aside>
        <el-main class="main-area">
            <router-view />
        </el-main>
    </el-container>

    <!-- 移动端布局 -->
    <div v-else class="mobile-shell">
        <header class="mobile-header">
            <div class="mobile-brand">
                <el-icon :size="18" color="#3b82f6"><VideoCameraFilled /></el-icon>
                <span>JavSpy</span>
            </div>
            <el-button link :loading="pinging" @click="onPing" :title="pingText">
                <el-icon :size="17"><Connection /></el-icon>
            </el-button>
            <el-button link :loading="embySyncing" @click="onEmbySync" :title="embyText">
                <el-icon :size="17"><Monitor /></el-icon>
            </el-button>
            <el-button link :loading="starSyncing" @click="onStarSync" :title="starSyncText">
                <el-icon :size="17"><UserFilled /></el-icon>
            </el-button>
        </header>
        <main class="mobile-main">
            <router-view />
        </main>
        <nav class="mobile-tabbar">
            <router-link to="/" class="tab" exact-active-class="tab-active">
                <el-icon :size="20"><Collection /></el-icon>
                <span>影片库</span>
            </router-link>
            <router-link to="/newest" class="tab" exact-active-class="tab-active">
                <el-icon :size="20"><Clock /></el-icon>
                <span>最新</span>
            </router-link>
            <router-link to="/star" class="tab" exact-active-class="tab-active">
                <el-icon :size="20"><User /></el-icon>
                <span>演员</span>
            </router-link>
            <router-link to="/scrape" class="tab" exact-active-class="tab-active">
                <el-icon :size="20"><MagicStick /></el-icon>
                <span>刮削</span>
            </router-link>
            <router-link to="/emby-duplicate" class="tab" exact-active-class="tab-active">
                <el-icon :size="20"><CopyDocument /></el-icon>
                <span>去重</span>
            </router-link>
            <router-link to="/pan115" class="tab" exact-active-class="tab-active">
                <el-icon :size="20"><Setting /></el-icon>
                <span>115</span>
            </router-link>
        </nav>
    </div>

    <!-- 磁力暂存：全局悬浮按钮 -->
    <el-badge
        :value="stagedCount"
        :hidden="stagedCount === 0"
        :max="99"
        class="staging-fab-badge"
        :class="{ 'is-mobile': isMobile }"
    >
        <el-button
            class="staging-fab"
            type="primary"
            circle
            size="large"
            @click="stagingVisible = true"
        >
            <el-icon :size="20"><Files /></el-icon>
        </el-button>
    </el-badge>
    <StagingPanel v-model="stagingVisible" />
</template>

<script setup>
import { ref, onMounted, onBeforeUnmount } from 'vue'
import { ElMessage } from 'element-plus'
import { javbusApi } from '@/api'
import { stagedCount } from '@/store/staging'
import StagingPanel from '@/components/StagingPanel.vue'
import { useMobile } from '@/composables/useMobile'

const isMobile = useMobile()

const pinging = ref(false)
const pingText = ref('后端连通性检测')
const stagingVisible = ref(false)

const embySyncing = ref(false)
const embyText = ref('Emby 状态加载中...')

const starSyncing = ref(false)
const starSyncText = ref('演员信息：未同步')
let starSyncTimer = null

/** 时间戳/ISO 字符串 -> "YYYY-MM-DD HH:mm"，空返回 '从未同步'。 */
function formatDate(v) {
    if (!v) return '从未同步'
    const d = new Date(v)
    if (isNaN(d.getTime())) return String(v)
    const p = (n) => String(n).padStart(2, '0')
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

async function loadEmbyStatus() {
    try {
        const res = await javbusApi.embyStatus()
        const s = res.data || {}
        if (!s.enabled) {
            embyText.value = 'Emby 未启用'
            return
        }
        if (s.refreshPending) {
            embyText.value = 'Emby 已变更 · 番号待同步'
            return
        }
        embyText.value =
            'Emby ' + (s.count ?? 0) + ' 部 · ' +
            (s.todaySynced ? '今日已同步' : '上次 ' + formatDate(s.lastSyncAt))
    } catch (e) {
        embyText.value = 'Emby 状态未知'
    }
}

async function onEmbySync() {
    if (embySyncing.value) return
    embySyncing.value = true
    try {
        const res = await javbusApi.embySync()
        if (res.success) {
            ElMessage.success('Emby 同步完成：' + (res.data?.count ?? 0) + ' 部')
        } else {
            ElMessage.error(res.message || '同步失败')
        }
        await loadEmbyStatus()
    } catch (e) {
        ElMessage.error('Emby 同步失败：' + e.message)
    } finally {
        embySyncing.value = false
    }
}

/** 拉取一次演员同步状态并更新文本。 */
async function loadStarSyncStatus() {
    try {
        const res = await javbusApi.starSyncStatus()
        const s = res.data || {}
        if (s.running) {
            starSyncing.value = true
            starSyncText.value =
                `演员同步 ${s.done}/${s.total}（成功 ${s.success} · 失败 ${s.fail}）`
        } else {
            starSyncing.value = false
            if (s.total > 0 && s.lastRunAt) {
                starSyncText.value = `演员信息：上次 ${formatDate(s.lastRunAt)} · 成功 ${s.success}`
            } else {
                starSyncText.value = '演员信息：未同步'
            }
            stopStarSyncPolling()
        }
    } catch (e) {
        starSyncText.value = '演员信息：状态未知'
    }
}

function startStarSyncPolling() {
    if (starSyncTimer) return
    starSyncTimer = setInterval(loadStarSyncStatus, 2000)
}

function stopStarSyncPolling() {
    if (starSyncTimer) {
        clearInterval(starSyncTimer)
        starSyncTimer = null
    }
}

async function onStarSync() {
    if (starSyncing.value) return
    try {
        const res = await javbusApi.starSync()
        if (res.success) {
            ElMessage.success('已开始批量同步演员信息')
            starSyncing.value = true
            startStarSyncPolling()
            loadStarSyncStatus()
        } else {
            ElMessage.warning(res.message || '未开始同步')
            loadStarSyncStatus()
        }
    } catch (e) {
        ElMessage.error('启动演员同步失败：' + e.message)
    }
}

async function onPing() {
    pinging.value = true
    try {
        const res = await javbusApi.ping()
        const ok = res.success && (res.data || '').startsWith('OK')
        pingText.value = ok ? '后端正常' : '后端异常'
        ElMessage[ok ? 'success' : 'error'](res.data || '未知结果')
    } catch (e) {
        pingText.value = '后端异常'
        ElMessage.error('后端不可达：' + e.message)
    } finally {
        pinging.value = false
    }
}

onMounted(() => {
    loadEmbyStatus()
    loadStarSyncStatus()
    window.addEventListener('javspy:emby-changed', loadEmbyStatus)
})

onBeforeUnmount(() => {
    stopStarSyncPolling()
    window.removeEventListener('javspy:emby-changed', loadEmbyStatus)
})
</script>

<style scoped>
.app-shell {
    height: 100vh;
}

.sidebar {
    background: #fff;
    border-right: 1px solid #e9eef2;
    display: flex;
    flex-direction: column;
    overflow: hidden;
}

.brand {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 18px 20px;
    font-size: 18px;
    font-weight: 700;
    color: #1e293b;
    border-bottom: 1px solid #f1f5f9;
}

.side-menu {
    border-right: none;
    flex: 1;
    overflow-y: auto;
    padding-top: 8px;
}

.sidebar-footer {
    padding: 14px 16px;
    border-top: 1px solid #f1f5f9;
}

.emby-box {
    margin-bottom: 6px;
}

.emby-text {
    font-size: 11px;
    color: #94a3b8;
    line-height: 1.4;
    padding-left: 2px;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
}

.main-area {
    background: #f5f7fa;
    padding: 20px 24px;
    overflow-y: auto;
}

/* ===== 移动端 ===== */
.mobile-shell {
    min-height: 100vh;
    padding-top: 54px;
    padding-bottom: 72px;
}

.mobile-header {
    position: fixed;
    top: 0;
    left: 0;
    right: 0;
    height: 52px;
    z-index: 2000;
    background: #fff;
    border-bottom: 1px solid #e9eef2;
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 0 16px;
}

.mobile-brand {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 17px;
    font-weight: 700;
    color: #1e293b;
}

.mobile-main {
    padding: 12px;
}

.mobile-tabbar {
    position: fixed;
    left: 0;
    right: 0;
    bottom: 0;
    z-index: 2000;
    height: 58px;
    padding-bottom: env(safe-area-inset-bottom);
    background: #fff;
    border-top: 1px solid #e9eef2;
    display: flex;
    align-items: stretch;
}

.tab {
    flex: 1;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 2px;
    color: #64748b;
    text-decoration: none;
    font-size: 11px;
    -webkit-tap-highlight-color: transparent;
}

.tab-active {
    color: #3b82f6;
}

/* 磁力暂存悬浮按钮 */
.staging-fab-badge {
    position: fixed;
    right: 24px;
    bottom: 28px;
    z-index: 3000;
}

.staging-fab-badge.is-mobile {
    right: 16px;
    bottom: 78px;
}

.staging-fab {
    box-shadow: 0 6px 18px rgba(37, 99, 235, 0.35);
}
</style>
