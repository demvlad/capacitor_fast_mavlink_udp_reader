export interface FastUdpPlugin {
  echo(options: { value: string }): Promise<{ value: string }>;
}
