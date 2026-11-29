We want all local variables, fields, and parameters to be declared "final" as far as possible.

Do not declare classes "final" by default. Restrict final classes to concrete, well-argued cases for preventing inheritance, taking into account that final classes can limit testability. The preference for final local variables, fields, and parameters does not extend to class declarations.

We want all literals used as parameters (true, false, numeric literals, Optional.empty() and null) to be prefixed with a comment telling the parameter name. Exception: when a method takes a single parameter and the method name already conveys its semantics (e.g. a lone boolean argument to a setter like setUseStartTimeInference(true)), do not add the comment.

We want a single exit point in any method only, so no multiple "return" statements.

Avoid unnecessary empty lines. If you feel like you need to separate code within a single method into "sections", consider using double-slash comments to explain what the next section is.

We want a zero-warning workspace. Always remove unused imports and check Eclipse workspace warnings as well as errors before completing Java changes.

Use "device mapping lookup" when referring to looking up device-to-competitor or device-to-mark mappings; "mapping lookup" alone is too unspecific. Preserve this distinction in code comments and documentation.

For cache or snapshot freshness, use names such as "isUpToDate" and prose such as "up-to-date" rather than "current". In sailing, "current" is a domain term for water moving over ground; avoid confusing it with freshness in names and documentation.

Write instructional, context-rich Javadoc for someone encountering the class for the first time. Explain its domain context, purpose, assumptions, and why non-obvious behavior is necessary, using readable prose and examples where helpful. Connect explanations to the relevant classes and methods with {@link ...} references. Avoid overly compact or abbreviated summaries that require prior knowledge of the implementation or discussion.

## Jenkins build workflow

Use `cjj <issue-number>` to create the Jenkins job, then push the bug branch. GitHub Actions automatically triggers Jenkins after the preceding workflow completes. Do not manually launch the Jenkins build after creating the job or pushing, unless the user explicitly requests a manual build. An initially idle Jenkins job is expected while GitHub Actions runs.
