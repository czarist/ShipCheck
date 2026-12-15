// Types of proxy.conf.mjs for the test that loads it (the dev server itself reads the .mjs file).
export interface ProxyEntry {
  target: string;
  changeOrigin: boolean;
  secure: boolean;
  headers: Record<string, string>;
}

declare const config: Record<string, ProxyEntry>;
export default config;
