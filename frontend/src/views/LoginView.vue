<script setup lang="ts">
import { ElMessage } from 'element-plus'
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '../stores/auth'

const router = useRouter()
const route = useRoute()
const authStore = useAuthStore()

const form = reactive({ username: '', password: '' })
const loading = ref(false)

async function submit() {
  if (!form.username.trim() || !form.password) {
    ElMessage.warning('请输入用户名和密码')
    return
  }
  loading.value = true
  try {
    await authStore.login(form.username.trim(), form.password)
    const redirect = typeof route.query.redirect === 'string' && route.query.redirect.startsWith('/')
      ? route.query.redirect
      : '/overview'
    router.replace(redirect)
  } catch (e: any) {
    ElMessage.error(e.message || '登录失败')
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <div class="water-background" aria-hidden="true">
      <svg viewBox="0 0 1600 1000" preserveAspectRatio="xMidYMid slice" fill="none">
        <defs>
          <linearGradient id="bg-back" x1="240" y1="440" x2="1280" y2="1060" gradientUnits="userSpaceOnUse">
            <stop stop-color="#91caff" stop-opacity=".12" />
            <stop offset="1" stop-color="#4096ff" stop-opacity=".34" />
          </linearGradient>
          <linearGradient id="bg-front" x1="460" y1="620" x2="1040" y2="1160" gradientUnits="userSpaceOnUse">
            <stop stop-color="#bae0ff" stop-opacity=".14" />
            <stop offset="1" stop-color="#0958d9" stop-opacity=".2" />
          </linearGradient>
        </defs>
        <path d="M-240 780C120 520 420 1050 760 730C1100 410 1350 760 1840 350V1200H-240Z" fill="url(#bg-back)" />
        <path d="M-260 1090C160 810 500 1040 860 790C1220 540 1500 800 1860 490V1200H-260Z" fill="url(#bg-front)" />
      </svg>
    </div>

    <main class="login-panel">
      <section class="intro">
        <div class="brand">
          <span class="logo">
            <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" stroke-width="1.8"
              stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <ellipse cx="12" cy="5" rx="9" ry="3" />
              <path d="M3 5v14c0 1.66 4.03 3 9 3s9-1.34 9-3V5" />
              <path d="M3 12c0 1.66 4.03 3 9 3s9-1.34 9-3" />
            </svg>
          </span>
          <div class="name">数仓建模平台</div>
        </div>

        <div class="intro-copy">
          <div class="eyebrow">DATA MODELING &amp; STANDARDS</div>
          <h1>标准驱动建模<br /><span>发布可核验、可稽核</span></h1>
        </div>

        <div class="flow-canvas" aria-hidden="true">
          <svg class="flow-lines" viewBox="0 0 360 150" fill="none">
            <path d="M78 45C122 45 122 75 166 75" stroke="rgba(255,255,255,0.55)" stroke-width="1.5" stroke-dasharray="5 6" />
            <path d="M78 105C122 105 122 75 166 75" stroke="rgba(255,255,255,0.55)" stroke-width="1.5" stroke-dasharray="5 6" />
            <path d="M206 75H290" stroke="rgba(255,255,255,0.55)" stroke-width="1.5" stroke-dasharray="5 6" />
          </svg>
          <div class="flow-node source-one"><span class="node-dot" />数据标准</div>
          <div class="flow-node source-two"><span class="node-dot" />引擎方言</div>
          <div class="flow-node engine">模型设计</div>
          <div class="flow-node target"><span class="node-dot success" />发布核验</div>
        </div>

        <div class="features">
          <span>版本化标准</span>
          <span>双维风险</span>
          <span>落标稽核</span>
        </div>
      </section>

      <section class="form-section">
        <div class="form-heading">
          <div class="welcome">欢迎回来</div>
          <h2>登录账号</h2>
        </div>

        <el-form class="login-form" label-position="top" size="large" @submit.prevent="submit">
          <el-form-item label="用户名">
            <el-input v-model="form.username" autocomplete="username" autofocus placeholder="请输入用户名" />
          </el-form-item>
          <el-form-item label="密码">
            <el-input v-model="form.password" type="password" show-password autocomplete="current-password" placeholder="请输入密码" />
          </el-form-item>
          <el-button type="primary" native-type="submit" :loading="loading" class="submit">
            {{ loading ? '正在登录' : '登录' }}
          </el-button>
        </el-form>
      </section>
    </main>
  </div>
</template>

<style scoped>
.login-page {
  position: relative;
  min-height: 100%;
  display: grid;
  place-items: center;
  box-sizing: border-box;
  padding: 40px 24px;
  overflow: hidden;
  background:
    linear-gradient(rgba(22, 119, 255, 0.025) 1px, transparent 1px),
    linear-gradient(90deg, rgba(22, 119, 255, 0.025) 1px, transparent 1px),
    #f5f8fc;
  background-size: 32px 32px;
}

.water-background {
  position: absolute;
  inset: 0;
  pointer-events: none;
}

.water-background svg {
  display: block;
  width: 100%;
  height: 100%;
}

.login-panel {
  position: relative;
  width: 900px;
  max-width: 100%;
  min-height: 540px;
  display: flex;
  overflow: hidden;
  background: rgba(255, 255, 255, 0.98);
  border: 1px solid rgba(255, 255, 255, 0.9);
  border-radius: 20px;
  box-shadow: 0 24px 70px rgba(31, 68, 122, 0.13), 0 4px 16px rgba(31, 68, 122, 0.05);
}

.intro {
  position: relative;
  width: 44%;
  flex: none;
  box-sizing: border-box;
  padding: 36px 38px 30px;
  color: #fff;
  background:
    radial-gradient(circle at 85% 15%, rgba(145, 202, 255, 0.28), transparent 35%),
    linear-gradient(145deg, #0958d9 0%, #1677ff 55%, #3b6ef5 100%);
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
}

.logo {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 42px;
  height: 42px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.16);
  border: 1px solid rgba(255, 255, 255, 0.2);
}

.name {
  font-size: 18px;
  font-weight: 600;
}

.intro-copy {
  margin-top: 56px;
}

.eyebrow {
  margin-bottom: 12px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 2px;
  color: rgba(255, 255, 255, 0.65);
}

.intro-copy h1 {
  margin: 0;
  font-size: 28px;
  line-height: 1.45;
  font-weight: 600;
}

.intro-copy h1 span {
  color: #d6e8ff;
}

.flow-canvas {
  position: relative;
  height: 142px;
  margin-top: 32px;
}

.flow-lines {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
}

.flow-node {
  position: absolute;
  display: flex;
  align-items: center;
  gap: 7px;
  height: 32px;
  padding: 0 11px;
  font-size: 11px;
  color: rgba(255, 255, 255, 0.92);
  background: rgba(255, 255, 255, 0.12);
  border: 1px solid rgba(255, 255, 255, 0.18);
  border-radius: 8px;
}

.source-one { top: 24px; left: 0; }
.source-two { top: 84px; left: 0; }
.engine {
  top: 52px;
  left: 50%;
  height: 44px;
  padding: 0 16px;
  transform: translateX(-50%);
  font-size: 12px;
  font-weight: 600;
  color: #1677ff;
  background: #fff;
  border: 0;
  border-radius: 10px;
  box-shadow: 0 8px 24px rgba(0, 38, 107, 0.2);
}
.target { top: 58px; right: 0; }

.node-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #91caff;
}

.node-dot.success {
  background: #95de64;
}

.features {
  display: flex;
  gap: 20px;
  margin-top: 28px;
  font-size: 12px;
  color: rgba(255, 255, 255, 0.68);
}

.form-section {
  flex: 1;
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 48px 58px;
}

.form-heading {
  margin-bottom: 28px;
}

.welcome {
  margin-bottom: 8px;
  font-size: 12px;
  font-weight: 500;
  letter-spacing: 1px;
  color: var(--el-color-primary);
}

.form-heading h2 {
  margin: 0;
  font-size: 24px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.submit {
  width: 100%;
  height: 44px;
  margin-top: 8px;
  font-size: 15px;
  letter-spacing: 3px;
  border-radius: 8px;
  background: linear-gradient(135deg, #4096ff, #1677ff);
}

@media (max-width: 800px) {
  .intro { display: none; }
  .login-panel { width: 420px; min-height: 0; }
  .form-section { padding: 36px 30px; }
}
</style>
