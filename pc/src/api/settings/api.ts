import {
  commands,
  KynthosDnsConfig,
  GamehubSettings,
  Result,
  SettingsConfigurationError,
} from "../../bindings";

export class GlobalSettingsApi {
  static async getGamehubSettings(): Promise<GamehubSettings> {
    return await commands.getGamehubSettings();
  }

  static async getDnsSettings(): Promise<KynthosDnsConfig> {
    return await commands.getDnsSettings();
  }

  static async setGamehubSettings(
    settings: GamehubSettings
  ): Promise<Result<null, SettingsConfigurationError>> {
    return await commands.changeGamehubSettings(settings);
  }

  static async setDnsSettings(
    settings: KynthosDnsConfig
  ): Promise<Result<null, SettingsConfigurationError>> {
    return await commands.changeDnsSettings(settings);
  }
}
