import { ChangeDetectionStrategy, Component, computed, input, output } from '@angular/core';
import { TranslatePipe } from '../i18n/translate.pipe';

/**
 * "21-40 of 134" with Previous and Next, for the offset and limit paging of docs/api.md. Offsets are
 * positions, so the owner of the list decides what a change of offset does (`offsetChange`).
 */
@Component({
  selector: 'app-pager',
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './pager.html',
})
export class Pager {
  readonly total = input.required<number>();
  readonly limit = input.required<number>();
  readonly offset = input.required<number>();
  readonly offsetChange = output<number>();

  protected readonly from = computed(() => (this.total() === 0 ? 0 : this.offset() + 1));
  protected readonly to = computed(() => Math.min(this.offset() + this.limit(), this.total()));
  protected readonly hasPrevious = computed(() => this.offset() > 0);
  protected readonly hasNext = computed(() => this.offset() + this.limit() < this.total());

  protected previous(): void {
    this.offsetChange.emit(Math.max(0, this.offset() - this.limit()));
  }

  protected next(): void {
    this.offsetChange.emit(this.offset() + this.limit());
  }
}
