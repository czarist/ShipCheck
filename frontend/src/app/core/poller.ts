/**
 * Calls `tick` over and over, `intervalMs` after the previous call has finished (never two at once), for as
 * long as `tick` answers `true`. `stop` ends it at once: a call that is still running is not waited for, and
 * what it returns is ignored. A `tick` that throws ends the polling.
 */
export class Poller {
  private timer: ReturnType<typeof setTimeout> | undefined;
  private generation = 0;
  private disposed = false;

  constructor(
    private readonly intervalMs: number,
    private readonly tick: () => Promise<boolean>,
  ) {}

  /** Starts (again) with a first call after one interval; does nothing once disposed. */
  start(): void {
    if (this.disposed) return;
    this.stop();
    this.schedule(this.generation);
  }

  stop(): void {
    this.generation += 1;
    if (this.timer !== undefined) clearTimeout(this.timer);
    this.timer = undefined;
  }

  /**
   * Stops for good. A `start` that comes later, such as the one of an answer that was still on its way when
   * the page was destroyed, does nothing.
   */
  dispose(): void {
    this.disposed = true;
    this.stop();
  }

  private schedule(generation: number): void {
    this.timer = setTimeout(() => {
      this.timer = undefined;
      void this.tick().then(
        (again) => {
          if (again && generation === this.generation) this.schedule(generation);
        },
        () => undefined,
      );
    }, this.intervalMs);
  }
}
