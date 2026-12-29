declare module '@novnc/novnc' {
  export interface RFBOptions {
    credentials?: { username?: string; password?: string; target?: string };
    shared?: boolean;
    wsProtocols?: string[];
  }

  export default class RFB {
    scaleViewport: boolean;
    resizeSession: boolean;
    clipViewport: boolean;
    dragViewport: boolean;
    viewOnly: boolean;
    qualityLevel: number;
    compressionLevel: number;

    constructor(target: HTMLElement, urlOrChannel: string | WebSocket, options?: RFBOptions);
    addEventListener(type: string, listener: EventListenerOrEventListenerObject): void;
    removeEventListener(type: string, listener: EventListenerOrEventListenerObject): void;
    disconnect(): void;
    focus(): void;
    clipboardPasteFrom(text: string): void;
    sendKey(keysym: number, code?: string, down?: boolean): void;
  }
}
