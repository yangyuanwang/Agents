/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_API_BASE_URL: string
  readonly VITE_ACTUATOR_BASE_URL: string
  readonly VITE_APP_TITLE: string
  readonly VITE_PROXY_TARGET?: string
  readonly VITE_DEV_TENANT_ID?: string
  readonly VITE_DEV_TENANT_LABEL?: string
  readonly VITE_DEV_CREATED_BY?: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}

declare module '*.vue' {
  import type { DefineComponent } from 'vue'
  const component: DefineComponent<{}, {}, any>
  export default component
}
