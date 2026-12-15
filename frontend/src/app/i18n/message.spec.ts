import { describe, expect, it } from 'vitest';
import {
  type MessageArgs,
  MissingArgumentError,
  formatMessage,
  numberFormat,
  parseMessage,
} from './message';

const format = (source: string, args: MessageArgs = {}, tag = 'en'): string =>
  formatMessage(parseMessage(source), args, tag, source);

describe('parseMessage', () => {
  it('requires an other clause and rejects invalid syntax', () => {
    expect(() => parseMessage('{n, plural, one {# file}}')).toThrow();
    expect(() => parseMessage('{open')).toThrow();
  });

  it('reads markup as literal text', () => {
    expect(format('a <b>bold</b> word')).toBe('a <b>bold</b> word');
  });
});

describe('formatMessage', () => {
  it('writes literals, with quoted braces and apostrophes', () => {
    expect(format('Plain text')).toBe('Plain text');
    expect(format("Type '{'name'}' now")).toBe('Type {name} now');
    expect(format('Don’t')).toBe('Don’t');
  });

  it('writes string, number and date arguments', () => {
    expect(format('Hello, {name}', { name: 'Ana' })).toBe('Hello, Ana');
    expect(format('{n} files', { n: 1234.5 })).toBe('1,234.5 files');
    expect(format('{n} arquivos', { n: 1234.5 }, 'pt-BR')).toBe('1.234,5 arquivos');
    const date = new Date('2026-03-04T10:20:30Z');
    expect(format('{d}', { d: date })).toBe(
      new Intl.DateTimeFormat('en', { dateStyle: 'medium' }).format(date),
    );
  });

  it('formats {name, number} for the locale', () => {
    expect(format('{n, number}', { n: 1234567.891 })).toBe('1,234,567.891');
    expect(format('{n, number}', { n: 1234567.891 }, 'pt-BR')).toBe('1.234.567,891');
    expect(format('{n, number}', { n: '12' })).toBe('12');
  });

  it('formats dates and times with the short, medium and long styles', () => {
    const date = new Date('2026-03-04T10:20:30Z');
    for (const style of ['short', 'medium', 'long'] as const) {
      expect(format(`{d, date, ${style}}`, { d: date }, 'pt-BR')).toBe(
        new Intl.DateTimeFormat('pt-BR', { dateStyle: style }).format(date),
      );
      expect(format(`{d, time, ${style}}`, { d: date })).toBe(
        new Intl.DateTimeFormat('en', { timeStyle: style }).format(date),
      );
    }
    expect(format('{d, date}', { d: date })).toBe(format('{d, date, medium}', { d: date }));
    expect(format('{d, date, yyyy}', { d: date })).toBe(format('{d, date, medium}', { d: date }));
    expect(format('{d, date, short}', { d: date.toISOString() })).toBe(
      format('{d, date, short}', { d: date }),
    );
  });

  it('selects by value and falls back to other', () => {
    const message = '{kind, select, audio {Sound} video {Moving picture} other {Something}}';
    expect(format(message, { kind: 'audio' })).toBe('Sound');
    expect(format(message, { kind: 'video' })).toBe('Moving picture');
    expect(format(message, { kind: 'text' })).toBe('Something');
  });

  it('selects the plural category of the locale, with exact matches first, and writes # as a number', () => {
    const en = '{n, plural, =0 {No files} one {# file} other {# files}}';
    expect(format(en, { n: 0 })).toBe('No files');
    expect(format(en, { n: 1 })).toBe('1 file');
    expect(format(en, { n: 1500 })).toBe('1,500 files');
    const pt = '{n, plural, one {# arquivo} many {# de arquivos} other {# arquivos}}';
    expect(format(pt, { n: 1 }, 'pt-BR')).toBe('1 arquivo');
    expect(format(pt, { n: 1_000_000 }, 'pt-BR')).toBe('1.000.000 de arquivos');
    expect(format(pt, { n: 5 }, 'pt-BR')).toBe('5 arquivos');
  });

  it('nests select inside plural, and # belongs to the closest plural', () => {
    const message =
      '{n, plural, one {{kind, select, a {one A} other {one other}}} other {{kind, select, a {many As} other {many others}}}}';
    expect(format(message, { n: 1, kind: 'a' })).toBe('one A');
    expect(format(message, { n: 2, kind: 'z' })).toBe('many others');
    const inner = '{a, plural, other {{b, plural, other {# in b}}}}';
    expect(format(inner, { a: 1, b: 2 })).toBe('2 in b');
  });

  it('writes a # outside a plural as zero', () => {
    expect(formatMessage(parseMessage('{n, plural, other {#}}'), { n: 3 }, 'en')).toBe('3');
  });

  it('throws MissingArgumentError, naming the argument and the message', () => {
    const attempt = () => format('Hello, {name}', {});
    expect(attempt).toThrow(MissingArgumentError);
    expect(attempt).toThrow('Missing message argument "name" for: Hello, {name}');
    for (const source of [
      '{n, number}',
      '{d, date, short}',
      '{k, select, a {x} other {y}}',
      '{n, plural, other {#}}',
    ]) {
      expect(() => format(source, {})).toThrow(MissingArgumentError);
    }
    try {
      format('{x}', {});
    } catch (error) {
      expect((error as MissingArgumentError).argument).toBe('x');
      expect((error as MissingArgumentError).source).toBe('{x}');
    }
  });
});

describe('numberFormat', () => {
  it('is cached per tag', () => {
    expect(numberFormat('en')).toBe(numberFormat('en'));
    expect(numberFormat('en')).not.toBe(numberFormat('pt-BR'));
  });
});
