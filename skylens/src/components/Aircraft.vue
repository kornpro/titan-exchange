<template>
  <svg
    class="aircraft"
    viewBox="0 0 700 420"
    role="img"
    aria-label="항공기 점검 위치 도식"
  >
    <defs>
      <linearGradient id="airbody" x1="0" x2="1">
        <stop stop-color="#b6c6d2" />
        <stop offset=".47" stop-color="#fff" />
        <stop offset="1" stop-color="#c5d4df" />
      </linearGradient>
    </defs>
    <g stroke="#91a7b9" stroke-width="1.3">
      <path
        fill="url(#airbody)"
        d="M350 33 C331 42 326 72 327 119 L317 187 95 285 95 309 327 258 335 340 280 376 281 389 350 370 419 389 420 376 365 340 373 258 605 309 605 285 383 187 373 119 C374 72 369 42 350 33Z"
      />
      <path fill="#aec5d4" d="M350 54L344 84H356Z" />
      <path
        fill="#e9f1f6"
        d="M232 234h29v64q-15 16-29 0z M439 234h29v64q-15 16-29 0z"
      />
      <path d="M350 100v250 M327 187l23 33 23-33" fill="none" opacity=".4" />
    </g>
    <circle cx="238" cy="261" r="27" fill="#12aaa5" opacity=".12" />
    <circle
      cx="238"
      cy="261"
      r="10"
      fill="#0d9c98"
      stroke="white"
      stroke-width="4"
    />
    <path d="M238 261L181 202H88" stroke="#0d9c98" fill="none" />
    <rect x="42" y="167" width="139" height="34" rx="8" fill="#0b7778" />
    <text x="111" y="189" fill="white" font-size="13" text-anchor="middle">
      좌측 날개 · 점검 위치
    </text>
    <circle cx="350" cy="116" r="6" fill="#91a7b9" />
    <circle cx="365" cy="338" r="6" fill="#91a7b9" />
  </svg>
</template>
