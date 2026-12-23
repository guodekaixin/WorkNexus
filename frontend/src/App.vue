<script setup>
import { computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppShell from './components/AppShell.vue'
import LoginView from './views/LoginView.vue'
import { authStore, initAuth } from './stores/auth'

const route = useRoute()
const router = useRouter()
const isLoginRoute = computed(() => route.path === '/login')

initAuth()

// Session invalidation (e.g. 401 from client.js) clears auth state reactively;
// leave protected routes immediately so the guard's redirect rule is honored.
watch(
  () => (isLoginRoute.value ? true : authStore.isAuthenticated || authStore.demoMode),
  (allowed) => {
    if (!allowed && route.path !== '/login') {
      router.replace({ path: '/login', query: { redirect: route.fullPath } })
    }
  },
)
</script>

<template>
  <LoginView v-if="isLoginRoute" />
  <AppShell v-else>
    <router-view />
  </AppShell>
</template>
