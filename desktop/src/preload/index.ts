import { contextBridge, ipcRenderer } from 'electron';
import { createApi, type IpcRendererLike } from './api';

// The sandboxed preload: one self-contained file once bundled (a sandboxed preload cannot
// require local files). It exposes the frozen API and nothing else.
contextBridge.exposeInMainWorld('shipcheckDesktop', createApi(ipcRenderer as IpcRendererLike));
