<script setup lang="ts">
defineProps<{ value: string }>();
</script>
<template>
  <span
    :class="[
      'badge',
      value.includes('완료') || value === '연결됨'
        ? 'teal-badge'
        : value.includes('대기') || value.includes('보완')
          ? 'amber'
          : '',
    ]"
    >{{ value }}</span
  >
</template>
