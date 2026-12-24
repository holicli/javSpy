<template>
    <el-dialog v-model="visible" :title="code + ' 磁力链接'" :width="dialogWidth" top="6vh" destroy-on-close>
        <div v-if="loading" class="body">
            <el-skeleton :rows="5" animated />
        </div>

        <el-alert v-else-if="error" :title="error" type="error" :closable="false" show-icon />

        <div v-else-if="magnets.length === 0" class="body empty">
            <el-empty description="该影片暂无磁力链接" :image-size="90" />
            <el-button type="danger" plain :loading="refreshing" @click="refresh" style="margin-top: 12px">
                刷新磁力（重新从 javbus 获取）
            </el-button>
        </div>

        <template v-else>
            <div class="toolbar-line">
                <span class="text-muted">共 {{ magnets.length }} 条磁力</span>
                <div>
                    <el-button size="small" type="danger" plain :loading="refreshing" @click="refresh">
                        刷新磁力
                    </el-button>
                    <el-button size="small" type="warning" plain :disabled="magnets.length === 0" @click="stageAll">
                        暂存全部
                    </el-button>
                    <el-button size="small" type="primary" plain @click="copyAll">
                        复制全部
                    </el-button>
                </div>
            </div>
            <el-table :data="magnets" size="small" max-height="50vh" border>
                <el-table-column type="index" label="#" width="48" />
                <el-table-column label="名称" min-width="220" show-overflow-tooltip>
                    <template #default="{ row }">{{ row.name || row.magnet }}</template>
                </el-table-column>
                <el-table-column prop="sizeText" label="大小" width="90">
                    <template #default="{ row }">{{ row.sizeText || '—' }}</template>
                </el-table-column>
                <el-table-column prop="shareDate" label="分享日期" width="105">
                    <template #default="{ row }">{{ row.shareDate || '—' }}</template>
                </el-table-column>
                <el-table-column label="高清" width="60" align="center">
                    <template #default="{ row }">{{ row.hd ? '是' : '—' }}</template>
                </el-table-column>
                <el-table-column label="字幕" width="60" align="center">
                    <template #default="{ row }">{{ row.subtitle ? '是' : '—' }}</template>
                </el-table-column>
                <el-table-column label="操作" :width="isMobile ? 132 : 330" align="center" fixed="right">
                    <template #default="{ row }">
                        <div class="magnet-actions">
                            <el-button size="small" type="warning" plain @click="stage(row)">
                                暂存
                            </el-button>
                            <el-button size="small" type="primary" plain @click="copyOne(row)">
                                复制
                            </el-button>
                            <el-button size="small" type="success" plain @click="save(row)">
                                保存
                            </el-button>
                            <el-button
                                size="small"
                                type="primary"
                                :loading="downloading.has(row.magnet)"
                                @click="download(row.magnet)"
                            >
                                下载
                            </el-button>
                            <el-button
                                v-if="pan115.configured"
                                size="small"
                                type="primary"
                                plain
                                :loading="submitting115.has(row.magnet)"
                                @click="download115(row)"
                            >
                                115
                            </el-button>
                        </div>
                    </template>
                </el-table-column>
            </el-table>
        </template>
    </el-dialog>

    <Pan115AuthDialog v-model="authVisible" @authorized="onAuthorized" />
</template>

<script setup>
import { ref, computed, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { javbusApi, copyText } from '@/api'
import { stageMagnet, stageMagnets } from '@/store/staging'
import { useMobile } from '@/composables/useMobile'
import Pan115AuthDialog from './Pan115AuthDialog.vue'

const isMobile = useMobile()
const dialogWidth = computed(() => (isMobile.value ? '96%' : '820px'))

const props = defineProps({
    modelValue: { type: Boolean, default: false },
    code: { type: String, default: '' }
})
const emit = defineEmits(['update:modelValue'])

const visible = computed({
    get: () => props.modelValue,
    set: (v) => emit('update:modelValue', v)
})

const loading = ref(false)
const refreshing = ref(false)
const error = ref('')
const magnets = ref([])
const downloading = ref(new Set())
const submitting115 = ref(new Set())
const pan115 = ref({ configured: false, authorized: false })
const authVisible = ref(false)
// 等待扫码授权后要提交的磁力（不参与渲染，不需要响应式）
let pending115 = null

watch(visible, (v) => {
    if (v) {
        load()
        refreshPan115Status()
    } else {
        pending115 = null
    }
})

watch(authVisible, (v) => {
    if (!v) pending115 = null
})

async function refreshPan115Status() {
    try {
        const res = await javbusApi.pan115Status()
        const data = res.data || {}
        pan115.value = { configured: !!data.configured, authorized: !!data.authorized }
    } catch (e) {
        pan115.value = { configured: false, authorized: false }
    }
}

async function load() {
    loading.value = true
    error.value = ''
    magnets.value = []
    try {
        const res = await javbusApi.magnets(props.code)
        magnets.value = Array.isArray(res.data) ? res.data : []
    } catch (e) {
        error.value = e.message
    } finally {
        loading.value = false
    }
}

/** 重新拉取 JavBus 最新磁力并显示结果。 */
async function refresh() {
    refreshing.value = true
    try {
        const res = await javbusApi.refreshMagnets(props.code)
        if (Array.isArray(res.data?.magnets)) {
            magnets.value = res.data.magnets
        } else {
            await load()
        }
        ElMessage.success(res.message || '刷新完成')
    } catch (e) {
        ElMessage.error('刷新磁力失败：' + e.message)
    } finally {
        refreshing.value = false
    }
}

async function copyOne(row) {
    try {
        await copyText(row.magnet)
        ElMessage.success('已复制磁力链接')
    } catch (e) {
        ElMessage.error('复制失败：' + e.message)
    }
}

async function copyAll() {
    const text = magnets.value.map((m) => m.magnet).join('\n')
    try {
        await copyText(text)
        ElMessage.success('已复制全部 ' + magnets.value.length + ' 条磁力')
    } catch (e) {
        ElMessage.error('复制失败：' + e.message)
    }
}

/** 暂存单条磁力（前端本地暂存，不写数据库）。 */
function stage(row) {
    if (stageMagnet({ code: props.code, magnet: row.magnet, name: row.name, sizeText: row.sizeText, shareDate: row.shareDate })) {
        ElMessage.success('已暂存到本地')
    } else {
        ElMessage.info('该磁力已在暂存区')
    }
}

/** 暂存当前影片的全部磁力。 */
function stageAll() {
    const added = stageMagnets(
        magnets.value.map((m) => ({
            code: props.code,
            magnet: m.magnet,
            name: m.name,
            sizeText: m.sizeText,
            shareDate: m.shareDate
        }))
    )
    ElMessage.success(added > 0 ? '已暂存 ' + added + ' 条磁力' : '全部磁力已在暂存区')
}

async function save(row) {
    try {
        await javbusApi.saveMagnet(props.code, row.magnet)
        ElMessage.success('磁力已保存')
    } catch (e) {
        ElMessage.error('保存失败：' + e.message)
    }
}

async function download(magnet) {
    if (downloading.value.has(magnet)) return
    downloading.value.add(magnet)
    try {
        const res = await javbusApi.downloadMagnet(props.code, magnet)
        if (res.data === 'ALREADY_EXISTS') {
            ElMessage.info(res.message || '已存在')
        } else {
            ElMessage.success(res.message || '已提交到 qBittorrent')
        }
        window.dispatchEvent(new Event('javspy:downloads-changed'))
    } catch (e) {
        ElMessage.error('提交下载失败：' + e.message)
    } finally {
        downloading.value.delete(magnet)
    }
}

/** 提交到 115 云下载：未授权时先弹扫码框，授权成功后自动继续提交。 */
async function download115(row) {
    if (submitting115.value.has(row.magnet)) return
    if (!pan115.value.configured) {
        ElMessage.warning('请先在「115 配置」页面填写 AppID')
        return
    }
    if (!pan115.value.authorized) {
        pending115 = { magnet: row.magnet }
        authVisible.value = true
        return
    }
    submitting115.value.add(row.magnet)
    try {
        const res = await javbusApi.downloadMagnet115(props.code, row.magnet)
        if (res.data === 'ALREADY_EXISTS') {
            ElMessage.info(res.message || '115 中已存在')
        } else {
            ElMessage.success(res.message || '已提交到 115 云下载')
        }
        window.dispatchEvent(new Event('javspy:downloads-changed'))
    } catch (e) {
        const msg = e.message || ''
        if (msg.includes('授权')) {
            pan115.value.authorized = false
            pending115 = { magnet: row.magnet }
            authVisible.value = true
            ElMessage.warning(msg)
        } else {
            ElMessage.error('115 云下载失败：' + msg)
        }
    } finally {
        submitting115.value.delete(row.magnet)
    }
}

function onAuthorized() {
    pan115.value.authorized = true
    const pending = pending115
    pending115 = null
    if (pending) download115(pending)
}
</script>

<style scoped>
.body {
    min-height: 160px;
}

.empty {
    display: flex;
    justify-content: center;
    padding: 10px 0;
}

.toolbar-line {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-bottom: 10px;
}

.magnet-actions {
    display: flex;
    justify-content: center;
    gap: 6px;
}

.magnet-actions :deep(.el-button) {
    margin: 0;
}

@media (max-width: 767px) {
    .magnet-actions {
        display: grid;
        grid-template-columns: repeat(2, minmax(0, 1fr));
        gap: 4px;
    }
}
</style>
