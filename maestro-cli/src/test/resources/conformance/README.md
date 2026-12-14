# Flows for `EngineConformanceTest`

The flows the conformance test has an engine plan, check and run. They are written for the Maestro 2 engine.
An engine that reads flows written another way is checked with a folder of its own, laid out like this one
and named in `MAESTRO_CONFORMANCE_FLOWS`:

| File                       | What it has to be                                                               |
|----------------------------|---------------------------------------------------------------------------------|
| `passing.yaml`             | A flow that passes on any device, without an app, when given `GREETING=hello`, and fails without it |
| `failing.yaml`             | A flow of three commands that fails at the second, on any device, without an app |
| `broken.yaml`              | A file that is not a flow the engine can read                                    |
| `workspace/`               | A workspace whose configuration has `first` run before the other flows, and leaves them out when it fails |
| `workspace/first.yaml`     | A flow tagged `smoke` that needs `scripts/greet.js`                             |
| `workspace/second.yaml`    | A flow tagged `regression`, with the property `owner`: `conformance`            |
