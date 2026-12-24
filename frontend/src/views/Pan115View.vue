<template>
    <section class="settings" v-loading="busy">
        <header>
            <h1>115 云下载</h1>
            <el-tag v-if="saved" :type="saved.authorized ? 'success' : 'info'">
                {{ saved.authorized ? '已授权' : saved.clientId ? '待扫码' : '未配置' }}
            </el-tag>
        </header>
        <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
        <el-button v-if="!saved && !busy" @click="load">重新加载</el-button>
        <template v-if="saved">
            <el-card shadow="never">
                <el-form label-position="top" @submit.prevent="save">
                    <el-form-item label="应用 AppID">
                        <el-input v-model.trim="form.clientId" maxlength="128" clearable placeholder="填写 115 开放平台的 AppID" />
                        <p>在 <a href="https://open.115.com/" target="_blank" rel="noopener noreferrer">115 开放平台</a> 获取，留空保存可关闭云下载。</p>
                    </el-form-item>
                    <el-form-item label="保存目录 ID">
                        <el-input v-model.trim="form.saveDirId" inputmode="numeric" maxlength="32" placeholder="0" />
                        <p>填写数字 ID，不是目录路径。填 0 或留空使用默认下载目录。</p>
                    </el-form-item>
                    <el-button type="primary" native-type="submit" :disabled="!dirty || busy">保存配置</el-button>
                    <el-button :disabled="!dirty" @click="restore">撤销修改</el-button>
                </el-form>
            </el-card>
            <el-card shadow="never">
                <h2>账号授权</h2>
                <p>{{ dirty ? '请先保存或撤销修改。' : !saved.clientId ? '保存 AppID 后即可扫码。' : saved.authorized ? '可以在磁力列表中点击「115」提交下载。' : '用手机 115 App 扫码并确认授权。' }}</p>
                <el-button type="primary" plain :disabled="dirty || !saved.clientId" @click="authVisible = true">
                    {{ saved.authorized ? '重新扫码授权' : '扫码授权' }}
                </el-button>
                <el-button :disabled="dirty" @click="load">刷新状态</el-button>
            </el-card>
        </template>
        <Pan115AuthDialog v-model="authVisible" @authorized="load" />
    </section>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { javbusApi } from '@/api'
import Pan115AuthDialog from '@/components/Pan115AuthDialog.vue'

const saved = ref(null)
const form = reactive({ clientId: '', saveDirId: '0' })
const authVisible = ref(false)
const busy = ref(false)
const error = ref('')
const dirty = computed(() => saved.value && (form.clientId !== saved.value.clientId || form.saveDirId !== saved.value.saveDirId))

function restore() {
    form.clientId = saved.value.clientId
    form.saveDirId = saved.value.saveDirId
    error.value = ''
}

async function update(request) {
    busy.value = true
    error.value = ''
    try {
        saved.value = (await request()).data
        restore()
        return true
    } catch (e) {
        error.value = e.message
        return false
    } finally {
        busy.value = false
    }
}

const load = () => update(javbusApi.pan115Config)
onMounted(load)

async function save() {
    if (busy.value || !dirty.value) return
    if (saved.value.clientId && form.clientId !== saved.value.clientId) {
        try {
            await ElMessageBox.confirm('更换或清空 AppID 会清除当前授权，之后需要重新扫码。', '确认修改', { type: 'warning' })
        } catch { return }
    }
    if (await update(() => javbusApi.savePan115Config({ ...form }))) ElMessage.success('115 配置已生效')
}
</script>

<style scoped>
.settings { max-width: 680px; margin: 0 auto; padding: 12px 0 84px; display: grid; gap: 16px; }
header { display: flex; align-items: center; gap: 12px; }
h1, h2 { margin: 0; font-size: 22px; }
h2 { font-size: 16px; }
p { color: var(--el-text-color-secondary); font-size: 13px; line-height: 1.65; margin: 8px 0 16px; }
.el-form-item p { margin-bottom: 0; }
a { color: var(--el-color-primary); }
</style>
