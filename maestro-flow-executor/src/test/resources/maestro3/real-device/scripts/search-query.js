// What the flow types into the search field: the term it was given, in lower case.
output.query = TERM.trim().toLowerCase()
// RUN_LABEL is optional, and it is a value only this script reads: no step types it or has it in its description.
// It is passed with `-e RUN_LABEL=<text>`, so that a run can check two things: that an `-e` value reaches a script
// (`output.labelled` is true when it did), and that the text is in no file of the output directory afterwards.
output.labelled = typeof RUN_LABEL === 'string' && RUN_LABEL.length > 0
