// What the flow types into the search field: the term it was given, in lower case.
output.query = TERM.trim().toLowerCase()
// RUN_LABEL is optional and is read here only: no step types it or has it in its description.
output.labelled = typeof RUN_LABEL === 'string' && RUN_LABEL.length > 0
