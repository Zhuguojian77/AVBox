package com.github.avbox.osc.offline

/**
 * 离线缓存失败原因。
 *
 * 全部以枚举表达，UI 层负责映射为本地化文案 —— 引擎层不得出现任何中文字面量
 * （`i18n_gate.py` 对非 ui 层同样要求 0 处中文）。
 */
enum class OfflineFailure {
    /**
     * 点播配置尚未就绪（进程刚起 / 正在切源）。
     *
     * 这不是任务的错：属于环境未就绪，**不消耗自动重试次数**，只退避后重新排队，
     * 否则冷启动/热启动那一瞬间的几次失败会把重试额度烧光，任务永久停在 FAILED。
     */
    CONFIG_NOT_READY,

    /** 数据源不存在或未启用 */
    SOURCE_MISSING,

    /** 数据源插件加载失败 */
    SPIDER_UNAVAILABLE,

    /** 集数原始地址为空 */
    RAW_URL_EMPTY,

    /** 数据源未返回播放信息 */
    PLAY_INFO_EMPTY,

    /** 解析超时 */
    RESOLVE_TIMEOUT,

    /** 解析过程抛异常 */
    RESOLVE_ERROR,

    /** 解析结果仍要求网页嗅探（明确不支持） */
    SNIFF_UNSUPPORTED,

    /** 解析接口不可用 / 未配置 */
    PARSE_UNAVAILABLE,

    /** 解析接口请求失败 */
    PARSE_HTTP_FAILED,

    /** 解析接口返回内容无效 */
    PARSE_RESULT_INVALID,

    /** 播放列表获取失败 */
    PLAYLIST_FETCH_FAILED,

    /** master 播放列表里没有可用子流 */
    PLAYLIST_NOT_FOUND,

    /** 播放列表内容不是有效 m3u8 */
    PLAYLIST_INVALID,

    /** 直播流（无 ENDLIST）不支持缓存 */
    PLAYLIST_LIVE_UNSUPPORTED,

    /** 使用了 #EXT-X-BYTERANGE 分片方式，不支持 */
    PLAYLIST_BYTERANGE_UNSUPPORTED,

    /** SAMPLE-AES 加密流不支持 */
    PLAYLIST_SAMPLE_AES_UNSUPPORTED,

    /** 播放列表没有可下载分片 */
    PLAYLIST_NO_SEGMENTS,

    /** 密钥下载失败 */
    KEY_FETCH_FAILED,

    /** init 段下载失败 */
    INIT_SEGMENT_FAILED,

    /** 分片下载失败 */
    SEGMENT_FAILED,

    /** 合并前置拼接失败 */
    CONCAT_FAILED,

    /** 下载请求失败（HTTP 非 2xx） */
    HTTP_FAILED,

    /** 分片链接失效，需要重新解析 */
    PLAYLIST_EXPIRED,

    /** 内容不是视频（网页错误页 / 占位图 / 空文件） */
    CONTENT_INVALID,

    /** 目录不可用 */
    STORAGE_UNAVAILABLE,

    /** 仅 Wi-Fi 模式下当前不是 Wi-Fi */
    WIFI_REQUIRED,

    /** 未知异常 */
    UNKNOWN,
}
