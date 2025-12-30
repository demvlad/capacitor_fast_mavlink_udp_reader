import { WebPlugin } from '@capacitor/core';
import type { 
  FastUdpPlugin, 
  PluginListenerHandle,
  PacketReceivedData 
} from './definitions';

export class FastUdpWeb extends WebPlugin implements FastUdpPlugin {
  async createSocket(): Promise<{ success: boolean }> {
    throw this.unavailable('FastUdp not available in browser');
  }

  async startReading(): Promise<void> {
    throw this.unavailable('FastUdp not available in browser');
  }

  async stopReading(): Promise<void> {
    throw this.unavailable('FastUdp not available in browser');
  }

  async closeSocket(): Promise<void> {
    throw this.unavailable('FastUdp not available in browser');
  }

  async getStats(): Promise<any> {
    throw this.unavailable('FastUdp not available in browser');
  }

  async addListener(
    eventName: string, 
    listenerFunc: (data: any) => void
  ): Promise<PluginListenerHandle> {
    console.warn('FastUdp not available in browser');
    
    return Promise.resolve({
      remove: async () => {
        console.log('Listener removed');
      }
    });
  }
}