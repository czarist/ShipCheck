/** First strong isolate: the start of a run of text that is laid out on its own, whatever it contains. */
const FSI = '\u{2068}';
/** Pop directional isolate: the end of that run. */
const PDI = '\u{2069}';
/** The four isolate controls (LRI, RLI, FSI, PDI): inside untrusted text they could close the isolate early. */
const ISOLATE_CONTROLS = /[\u{2066}-\u{2069}]/gu;
const REPLACEMENT = '\u{FFFD}';

/**
 * Untrusted text without the four isolate controls U+2066 to U+2069, each replaced by U+FFFD. A PDI inside the
 * text would end the isolate that wraps it (the `<bdi>` of a template as much as `isolate`), and what follows,
 * such as U+202E, would then reorder the text around it. The other bidirectional controls stay: the isolate
 * contains them.
 */
export const neutralize = (text: string): string => text.replace(ISOLATE_CONTROLS, REPLACEMENT);

/**
 * The plain-text equivalent of an HTML `<bdi>` element (docs/api.md, "Untrusted text"): the text is
 * isolated, so a bidirectional control inside it, such as U+202E, cannot reorder what is around it.
 * Used where untrusted text (a project name, a path, a module id) becomes the argument of a message,
 * because there the text is part of one sentence and cannot be wrapped in an element. Templates wrap
 * such text in `<bdi>` instead, with the text passed through `neutralize`.
 */
export const isolate = (text: string): string => `${FSI}${neutralize(text)}${PDI}`;
