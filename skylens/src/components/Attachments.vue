<script setup lang="ts">
defineProps<{ urls: string[] }>();
</script>
<template>
  <div class="attachments">
    <div v-for="url in urls" :key="url">
      <img
        v-if="url.endsWith('.jpg')"
        class="attachment"
        :src="url"
        alt="현장 촬영 사진"
      /><audio v-else controls :src="url" />
    </div>
  </div>
</template>
