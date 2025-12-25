import { registerPlugin } from '@capacitor/core';

import type { FastUdpPlugin } from './definitions';

const FastUdp = registerPlugin<FastUdpPlugin>('FastUdp', {
  web: () => import('./web').then((m) => new m.FastUdpWeb()),
});

export * from './definitions';
export { FastUdp };
