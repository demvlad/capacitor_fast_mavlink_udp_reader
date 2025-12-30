import { registerPlugin } from '@capacitor/core';
import type { FastUdpPlugin } from './definitions';

const FastUdp = registerPlugin<FastUdpPlugin>('FastUdp');

export * from './definitions';
export { FastUdp };