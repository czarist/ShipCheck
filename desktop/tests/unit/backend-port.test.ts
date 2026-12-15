import * as net from 'node:net';
import { describe, expect, it, vi } from 'vitest';
import { canBind, listenOnce, LOOPBACK, probeFreePort, type PortProbe } from '../../src/main/backend/port';
import { PORT_MAX, PORT_MIN, PORT_PROBE_ATTEMPTS } from '../../src/main/constants';

describe('probeFreePort (section 2.4)', () => {
  it('binds 127.0.0.1 with port 0 and returns the port it was given', async () => {
    const probe = vi.fn<PortProbe>().mockResolvedValue(41000);
    expect(await probeFreePort(probe)).toBe(41000);
    expect(probe).toHaveBeenCalledExactlyOnceWith('127.0.0.1', 0);
  });

  it('retries a failed probe up to PORT_PROBE_ATTEMPTS and then gives up', async () => {
    const probe = vi.fn<PortProbe>().mockRejectedValue(new Error('EADDRINUSE'));
    expect(await probeFreePort(probe)).toBeUndefined();
    expect(probe).toHaveBeenCalledTimes(PORT_PROBE_ATTEMPTS);
  });

  it('recovers when a later attempt works', async () => {
    const probe = vi.fn<PortProbe>().mockRejectedValueOnce(new Error('x')).mockResolvedValueOnce(42000);
    expect(await probeFreePort(probe)).toBe(42000);
    expect(probe).toHaveBeenCalledTimes(2);
  });

  it(`treats a port outside ${PORT_MIN} to ${PORT_MAX} as a failed attempt`, async () => {
    const probe = vi.fn<PortProbe>().mockResolvedValueOnce(80).mockResolvedValueOnce(70000).mockResolvedValueOnce(43000);
    expect(await probeFreePort(probe)).toBe(43000);
    expect(probe).toHaveBeenCalledTimes(3);
  });
});

describe('canBind', () => {
  it('is true when the probe binds that very port and false when it fails or answers another', async () => {
    expect(await canBind(41000, async () => 41000)).toBe(true);
    expect(await canBind(41000, async () => 41001)).toBe(false);
    expect(await canBind(41000, async () => { throw new Error('EADDRINUSE'); })).toBe(false);
  });
});

describe('listenOnce (the real probe)', () => {
  it('returns a free loopback port and leaves nothing listening', async () => {
    const port = await listenOnce(LOOPBACK, 0);
    expect(port).toBeGreaterThanOrEqual(PORT_MIN);
    expect(port).toBeLessThanOrEqual(PORT_MAX);
    await expect(
      new Promise<void>((resolve, reject) => {
        const socket = net.connect(port, LOOPBACK);
        socket.once('connect', () => { socket.destroy(); reject(new Error('something is still listening')); });
        socket.once('error', () => resolve());
      }),
    ).resolves.toBeUndefined();
  });

  it('refuses a port that is taken, and canBind says so', async () => {
    const holder = net.createServer();
    await new Promise<void>((resolve) => holder.listen(0, '127.0.0.1', resolve));
    const taken = (holder.address() as net.AddressInfo).port;
    try {
      await expect(listenOnce(LOOPBACK, taken)).rejects.toThrow();
      expect(await canBind(taken)).toBe(false);
    } finally {
      await new Promise<void>((resolve) => holder.close(() => resolve()));
    }
    expect(await canBind(taken)).toBe(true);
  });
});
