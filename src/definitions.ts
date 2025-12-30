export interface MavlinkRawData {
  raw: string; // Base64-encoded raw MAVLink binary data
}

export interface SocketConfig {
  port?: number;
  notification?: NotificationConfig;
}

export interface NotificationConfig {
  title?: string;
  text?: string;
  icon?: string;
  channelId?: string;
  channelName?: string;
}

export interface UpdateNotificationConfig {
  title?: string;
  text?: string;
  icon?: string;
}

export interface CreateSocketResult {
  success: boolean;
  port: number;
}

export interface UpdateNotificationResult {
  success: boolean;
}

// Новый интерфейс статистики с расширенной информацией о паузах
export interface PluginStats {
  // Основная статистика
  totalPacketsReceived: number;
  totalPacketsSentToJs: number;
  totalMavlinkPackets: number; // Добавлено
  isRunning: boolean;
  socketOpen: boolean;
  port: number;
  
  // Частоты
  udpFrequencyHz: number; // Средняя частота за всю сессию
  currentFrequencyHz: number; // Частота за последнюю секунду (новое)
  mavlinkFrequencyHz: number; // Частота MAVLink пакетов
  batchFrequencyHz: number;
  
  // Интервалы батчей
  totalBatchesSent: number;
  minBatchIntervalMs: number;
  maxBatchIntervalMs: number;
  lastBatchIntervalMs: number;
  
  // Статистика пауз между пакетами (новое)
  avgGapMs: number;        // Средняя пауза между пакетами
  maxGapMs: number;        // Максимальная пауза
  minGapMs: number;        // Минимальная пауза (новое)
  
  // Распределение пауз по категориям (новое)
  gapDistribution: {
    10: number;    // 0-10ms
    20: number;    // 11-20ms
    50: number;    // 21-50ms
    100: number;   // 51-100ms
    200: number;   // 101-200ms
    500: number;   // 201-500ms
    1000: number;  // 501-1000ms
    9999: number;  // >1000ms
  };
  
  // Проценты по категориям пауз (новое)
  goodGapsPercentage: number;   // Паузы <50ms
  goodGapsCount: number;        // Количество хороших пауз
  mediumGapsPercentage: number; // Паузы 50-200ms
  mediumGapsCount: number;      // Количество средних пауз
  badGapsPercentage: number;    // Паузы >200ms
  badGapsCount: number;         // Количество плохих пауз
}

declare module '@capacitor/core' {
  interface PluginRegistry {
    FastUdp: FastUdpPlugin;
  }
}

export interface FastUdpPlugin {
  // Основные методы
  createSocket(options: SocketConfig): Promise<CreateSocketResult>;
  startReading(): Promise<void>;
  stopReading(): Promise<void>;
  closeSocket(): Promise<void>;
  getStats(): Promise<PluginStats>;
  
  // НОВЫЙ МЕТОД: Обновление уведомления во время работы
  updateNotification(config: UpdateNotificationConfig): Promise<void>;

  // Слушатель для сырых MAVLink данных (единственный работающий вариант из Java кода)
  addListener(eventName: 'mavlinkRaw', listener: (data: MavlinkRawData) => void): PluginListenerHandle;
  removeAllListeners(): void;
}

// Вспомогательный интерфейс для обработки события
export interface PluginListenerHandle {
  remove: () => Promise<void>;
}

// Добавим константы для стандартных иконок
export const NotificationIcons = {
  DEFAULT: 'ic_default',
  DRONE: 'ic_drone',
  TELEMETRY: 'ic_telemetry',
  SATELLITE: 'ic_satellite',
  WARNING: 'ic_warning'
} as const;

export type NotificationIconType = typeof NotificationIcons[keyof typeof NotificationIcons];