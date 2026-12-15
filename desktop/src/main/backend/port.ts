import * as net from 'node:net';
import { PORT_PROBE_ATTEMPTS } from '../constants';
import { isValidPort } from './config';

// Section 2.4 of docs/desktop.md. The probe is the only listening socket the main process ever
// opens (CP17): bind 127.0.0.1 with the given port (0 = any), read the port, close at once.

export const LOOPBACK = '127.0.0.1';

/** Binds `host:port`, closes, and returns the port that was bound. Rejects when the bind fails. */
export type PortProbe = (host: string, port: number) => Promise<number>;

export const listenOnce: PortProbe = (host, port) =>
  new Promise<number>((resolve, reject) => {
    const server = net.createServer();
    server.unref();
    server.once('error', reject);
    server.listen({ host, port, exclusive: true }, () => {
      const address = server.address();
      const bound = typeof address === 'object' && address !== null ? address.port : 0;
      server.close(() => resolve(bound));
    });
  });

/**
 * A free port on 127.0.0.1, or `undefined` after `attempts` failures (then the caller reports
 * `backend.port_unavailable`).
 */
export async function probeFreePort(
  probe: PortProbe = listenOnce,
  attempts: number = PORT_PROBE_ATTEMPTS,
): Promise<number | undefined> {
  for (let attempt = 0; attempt < attempts; attempt += 1) {
    try {
      const port = await probe(LOOPBACK, 0);
      if (isValidPort(port)) return port;
    } catch {
      // Try again with a new probe.
    }
  }
  return undefined;
}

/** True when `port` can still be bound on 127.0.0.1 (a restart keeps its port if so). */
export async function canBind(port: number, probe: PortProbe = listenOnce): Promise<boolean> {
  try {
    return (await probe(LOOPBACK, port)) === port;
  } catch {
    return false;
  }
}
