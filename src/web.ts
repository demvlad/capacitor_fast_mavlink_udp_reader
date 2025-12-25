import { WebPlugin } from '@capacitor/core';

import type { FastUdpPlugin } from './definitions';

export class FastUdpWeb extends WebPlugin implements FastUdpPlugin {
  async echo(options: { value: string }): Promise<{ value: string }> {
    console.log('ECHO', options);
    return options;
  }
}
