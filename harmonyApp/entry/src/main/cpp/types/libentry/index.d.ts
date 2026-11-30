import { ArkUIViewController } from '@cpf-kmp-cmp/compose/src/main/cpp/types/libcompose_arkui_utils';

export function createController(
  dispatch: (id: string, kind: string, data: string) => void
): ArkUIViewController;
export function discardExportFile(directory: number, name: string, fd: number): void;
export function createExportFile(directory: number, name: string): number;
export function receive(id: string, kind: string, data: string): void;
export function back(): boolean;
export function releaseTransport(): void;
export function attachMirrorSurface(surfaceId: string): boolean;
export function detachMirrorSurface(surfaceId: string): void;
export function mirrorDecodeStart(width: number, height: number): number;
export function mirrorDecodePush(bytes: ArrayBuffer, presentationTimeUs: number, config: boolean, keyFrame: boolean): number;
export function mirrorRenderedFrames(): number;
export function mirrorReadHeader(bytes: ArrayBuffer): number[];

export interface WirelessAdbConnection {
  handle: number;
  maxData: number;
}
export function pairWireless(host: string, port: number, key: ArrayBuffer, pub: ArrayBuffer, password: string): { handle: number; result: Promise<string> };
export function cancelWirelessPairing(handle: number): void;
export function connectWireless(host: string, port: number, key: ArrayBuffer): Promise<WirelessAdbConnection>;
export function readWireless(handle: number, size: number, timeoutMs?: number): Promise<ArrayBuffer>;
export function writeWireless(handle: number, data: ArrayBuffer): Promise<void>;
export function closeWireless(handle: number): void;
