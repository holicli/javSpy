<template>
    <el-dialog
        v-model="visible"
        title="115 云下载授权"
        :width="dialogWidth"
        :close-on-click-modal="false"
        destroy-on-close
        append-to-body
    >
        <div class="auth-body">
            <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />

            <template v-else-if="qrcodeDataUrl">
                <div class="qrcode-box">
                    <img :src="qrcodeDataUrl" alt="115 授权二维码" class="qrcode-img" />
                    <div v-if="expired" class="qrcode-mask">
                        <span>二维码已失效</span>
                    </div>
                </div>
                <el-alert
                    :title="hint"
                    :type="state === 'invalid' ? 'error' : state === 'scanned' ? 'warning' : 'info'"
                    :closable="false"
                    show-icon
                />
                <p class="steps">
                    1. 打开手机 115 App，使用「扫一扫」<br />
                    2. 扫描上方二维码，并在手机上确认授权<br />
                    3. 确认后本窗口会自动关闭并继续提交下载
                </p>
            </template>

            <div v-else class="loading-box">
                <el-icon class="is-loading"><Loading /></el-icon>
                <span>正在生成二维码…</span>
            </div>
        </div>

        <template #footer>
            <el-button @click="visible = false">取消</el-button>
            <el-button type="primary" :loading="loading" @click="start">刷新二维码</el-button>
        </template>
    </el-dialog>
</template>

<script setup>
import { ref, computed, watch, onBeforeUnmount } from 'vue'
import { ElMessage } from 'element-plus'
import { Loading } from '@element-plus/icons-vue'
import QRCode from 'qrcode'
import { javbusApi } from '@/api'
import { useMobile } from '@/composables/useMobile'

const POLL_INTERVAL_MS = 800

const isMobile = useMobile()
const dialogWidth = computed(() => (isMobile.value ? '92%' : '420px'))

const props = defineProps({
    modelValue: { type: Boolean, default: false }
})
const emit = defineEmits(['update:modelValue', 'authorized'])

const visible = computed({
    get: () => props.modelValue,
    set: (v) => emit('update:modelValue', v)
})

const loading = ref(false)
const polling = ref(false)
const error = ref('')
const qrcodeDataUrl = ref('')
const state = ref('pending')
const hint = ref('')

const expired = computed(() => state.value === 'invalid')

// 每次打开/刷新二维码都会增加 generation，旧的轮询和请求结果随之作废
let generation = 0
let active = false

watch(visible, (v) => {
    if (v) {
        start()
    } else {
        stop()
    }
})

onBeforeUnmount(() => stop())

function stop() {
    generation++
    active = false
    polling.value = false
}

function delay(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms))
}

async function start() {
    const gen = ++generation
    active = true
    loading.value = true
    polling.value = false
    error.value = ''
    qrcodeDataUrl.value = ''
    state.value = 'pending'
    hint.value = ''
    try {
        const res = await javbusApi.pan115AuthStart()
        if (gen !== generation) return
        const sessionId = res.data?.sessionId
        const qrcode = res.data?.qrcode
        if (!sessionId || !qrcode) {
            throw new Error('115 授权接口未返回二维码')
        }
        const dataUrl = await QRCode.toDataURL(qrcode, { width: 240, margin: 1 })
        if (gen !== generation) return
        qrcodeDataUrl.value = dataUrl
        hint.value = '请使用手机 115 App 扫描二维码'
        loading.value = false
        poll(gen, sessionId)
    } catch (e) {
        if (gen !== generation) return
        loading.value = false
        active = false
        error.value = e.message || '生成授权二维码失败'
    }
}

async function poll(gen, sessionId) {
    polling.value = true
    try {
        while (gen === generation && active) {
            const res = await javbusApi.pan115AuthPoll(sessionId)
            if (gen !== generation || !active) return
            const data = res.data || {}
            if (data.state === 'authorized') {
                stop()
                ElMessage.success(data.message || '115 授权成功')
                emit('authorized')
                visible.value = false
                return
            }
            if (data.state === 'invalid') {
                stop()
                state.value = 'invalid'
                hint.value = data.message || '二维码已失效，请刷新二维码'
                return
            }
            state.value = data.state === 'scanned' ? 'scanned' : 'pending'
            hint.value =
                data.message ||
                (state.value === 'scanned' ? '已扫码，请在 115 App 中确认授权' : '请使用手机 115 App 扫描二维码')
            await delay(POLL_INTERVAL_MS)
        }
    } catch (e) {
        if (gen !== generation) return
        stop()
        state.value = 'error'
        error.value = e.message || '查询 115 授权状态失败'
    }
}
</script>

<style scoped>
.auth-body {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 12px;
    min-height: 120px;
}

.qrcode-box {
    position: relative;
    width: 240px;
    height: 240px;
    padding: 6px;
    border-radius: 8px;
    background: #fff;
    box-shadow: 0 0 0 1px var(--el-border-color-lighter);
}

.qrcode-img {
    display: block;
    width: 100%;
    height: 100%;
}

.qrcode-mask {
    position: absolute;
    inset: 0;
    display: flex;
    align-items: center;
    justify-content: center;
    border-radius: 8px;
    background: rgba(255, 255, 255, 0.86);
    color: var(--el-color-danger);
    font-weight: 600;
}

.steps {
    margin: 0;
    align-self: stretch;
    font-size: 13px;
    line-height: 1.8;
    color: var(--el-text-color-secondary);
}

.loading-box {
    display: flex;
    align-items: center;
    gap: 8px;
    min-height: 200px;
    color: var(--el-text-color-secondary);
}

.auth-body :deep(.el-alert) {
    width: 100%;
}
</style>
