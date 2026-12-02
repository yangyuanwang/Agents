<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'

import { useAuthStore } from '@/stores/auth'
import { isApiError } from '@/api/http'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const formRef = ref<FormInstance>()
const submitting = ref(false)
const changeMode = ref(route.query.changePassword === '1' || auth.forcePasswordChange)
const changeFormRef = ref<FormInstance>()
const changeSubmitting = ref(false)

const loginForm = reactive({ identifier: '', password: '' })
const changeForm = reactive({ currentPassword: '', newPassword: '', confirmPassword: '' })

const loginRules: FormRules = {
  identifier: [{ required: true, message: '请输入用户名或邮箱', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

const changeRules: FormRules = {
  currentPassword: [{ required: true, message: '请输入当前密码', trigger: 'blur' }],
  newPassword: [
    { required: true, message: '请输入新密码', trigger: 'blur' },
    { min: 12, message: '密码至少 12 个字符', trigger: 'blur' }
  ],
  confirmPassword: [
    {
      validator: (_rule, value: string, callback) => {
        if (!value || value !== changeForm.newPassword) callback(new Error('两次输入的密码不一致'))
        else callback()
      },
      trigger: 'blur'
    }
  ]
}

const returnTo = computed(() => {
  const target = route.query.returnTo
  return typeof target === 'string' && target.startsWith('/') ? target : '/dashboard'
})

async function submitLogin() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return
  submitting.value = true
  try {
    await auth.login(loginForm.identifier.trim(), loginForm.password)
    if (auth.forcePasswordChange) {
      changeMode.value = true
      ElMessage.warning('首次登录请先修改初始密码')
      return
    }
    await router.replace(returnTo.value)
  } catch (error) {
    // 401/423/429 已由拦截器按业务码展示，这里不重复弹错
    if (!isApiError(error)) ElMessage.error('登录失败')
  } finally {
    submitting.value = false
  }
}

async function submitChangePassword() {
  const valid = await changeFormRef.value?.validate().catch(() => false)
  if (!valid) return
  changeSubmitting.value = true
  try {
    await auth.changePassword(changeForm.currentPassword, changeForm.newPassword)
    ElMessage.success('密码已更新，请重新登录')
    await auth.logout()
    changeMode.value = false
    loginForm.password = ''
  } finally {
    changeSubmitting.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <div class="login-card">
      <div class="login-brand">
        <span class="login-logo">RAG</span>
        <h1>知识库管理平台</h1>
        <p>SMART WORKSPACE · V1.0</p>
      </div>

      <el-form
        v-if="!changeMode"
        ref="formRef"
        :model="loginForm"
        :rules="loginRules"
        label-position="top"
        @keyup.enter="submitLogin"
      >
        <el-form-item label="用户名 / 邮箱" prop="identifier">
          <el-input v-model="loginForm.identifier" placeholder="用户名或邮箱" autocomplete="username" />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="loginForm.password"
            type="password"
            placeholder="密码"
            show-password
            autocomplete="current-password"
          />
        </el-form-item>
        <el-button type="primary" class="login-submit" :loading="submitting" @click="submitLogin">
          登 录
        </el-button>
        <p class="login-hint">不开放公开注册；账号由系统管理员创建，初始密码首次登录后强制修改。</p>
      </el-form>

      <el-form
        v-else
        ref="changeFormRef"
        :model="changeForm"
        :rules="changeRules"
        label-position="top"
        @keyup.enter="submitChangePassword"
      >
        <el-alert type="warning" :closable="false" title="首次登录（或密码已重置），请先设置新密码" />
        <el-form-item label="当前密码" prop="currentPassword">
          <el-input v-model="changeForm.currentPassword" type="password" show-password autocomplete="current-password" />
        </el-form-item>
        <el-form-item label="新密码" prop="newPassword">
          <el-input v-model="changeForm.newPassword" type="password" show-password autocomplete="new-password" />
        </el-form-item>
        <el-form-item label="确认新密码" prop="confirmPassword">
          <el-input v-model="changeForm.confirmPassword" type="password" show-password autocomplete="new-password" />
        </el-form-item>
        <el-button type="primary" class="login-submit" :loading="changeSubmitting" @click="submitChangePassword">
          修改密码
        </el-button>
        <p class="login-hint">至少 12 个字符，包含大小写字母/数字/符号中的至少三类；修改后所有已登录设备将失效。</p>
      </el-form>
    </div>
  </div>
</template>

<style scoped>
.login-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: linear-gradient(135deg, #0f172a 0%, #1e293b 55%, #27374d 100%);
  padding: 24px;
}

.login-card {
  width: 380px;
  background: #fff;
  border-radius: 14px;
  padding: 30px 30px 24px;
  box-shadow: 0 18px 50px rgba(2, 6, 23, 0.45);
}

.login-brand {
  text-align: center;
  margin-bottom: 22px;
}

.login-logo {
  display: inline-flex;
  width: 44px;
  height: 44px;
  border-radius: 10px;
  background: var(--app-brand, #2563eb);
  color: #fff;
  align-items: center;
  justify-content: center;
  font-weight: 700;
}

.login-brand h1 {
  margin: 10px 0 2px;
  font-size: 18px;
}

.login-brand p {
  margin: 0;
  color: #94a3b8;
  font-size: 12px;
  letter-spacing: 0.08em;
}

.login-submit {
  width: 100%;
  margin-top: 4px;
}

.login-hint {
  color: #94a3b8;
  font-size: 12px;
  line-height: 1.6;
  margin: 12px 0 0;
}
</style>
