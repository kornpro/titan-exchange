<script setup lang="ts">
import { onMounted, onUnmounted } from "vue";
import { X, Info } from "lucide-vue-next";
import { useWorkspace } from "./stores/workspace";
const store = useWorkspace();
onMounted(store.start);
onUnmounted(store.stop);
</script>
<template>
  <RouterView />
  <div v-if="store.notice" role="status" class="toast">
    <Info :size="18" /><span>{{ store.notice }}</span
    ><button aria-label="알림 닫기" @click="store.notice = ''">
      <X :size="18" />
    </button>
  </div>
</template>
