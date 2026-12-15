/**
 * Calls `tick` again and again while it answers `true`, with a wait that grows after each call (`baseMs`, then
 * twice as long, and so on up to `maxMs`), never two calls at once. After `totalMs` of waiting it stops by
 * itself and calls `onGiveUp`, so a job that never ends does not keep the page asking forever. `stop` ends it
 * at once (a call that is still running is not waited for and its answer is ignored); `dispose` ends it for good.
 * A `tick` that throws ends the polling and calls `onGiveUp`, so a page never keeps a spinner for a job that
 * nobody asks about any more.
 */
export class BackoffPoller {
  private timer: ReturnType<typeof setTimeout> | undefined;
  private generation = 0;
  private disposed = false;
  private active = false;

  constructor(
    private readonly baseMs: number,
    private readonly maxMs: number,
    private readonly totalMs: number,
    private readonly tick: () => Promise<boolean>,
    private readonly onGiveUp: () => void,
  ) {}

  /** True from `start` until the polling ends: `tick` answered `false`, it gave up, or `stop`. */
  get running(): boolean {
    return this.active;
  }

  /**
   * Starts with a first call after one `baseMs`. Does nothing once disposed, and nothing while it already runs,
   * so a `tick` that asks for polling again does not take the growing wait back to the start.
   */
  start(): void {
    if (this.disposed || this.active) return;
    this.active = true;
    this.schedule(this.generation, 0, 0);
  }

  stop(): void {
    this.active = false;
    this.generation += 1;
    if (this.timer !== undefined) clearTimeout(this.timer);
    this.timer = undefined;
  }

  dispose(): void {
    this.disposed = true;
    this.stop();
  }

  private schedule(generation: number, attempt: number, waited: number): void {
    const wait = Math.min(this.maxMs, this.baseMs * 2 ** attempt);
    if (waited + wait > this.totalMs) {
      this.timer = undefined;
      this.active = false;
      this.onGiveUp();
      return;
    }
    this.timer = setTimeout(() => {
      this.timer = undefined;
      void this.tick().then(
        (again) => {
          if (generation !== this.generation) return;
          if (again) this.schedule(generation, attempt + 1, waited + wait);
          else this.active = false;
        },
        () => {
          if (generation !== this.generation) return;
          this.active = false;
          this.onGiveUp();
        },
      );
    }, wait);
  }
}
