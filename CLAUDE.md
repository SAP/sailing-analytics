# Web Search Preference

Your WebSearch tool is broken, don't use it. Instead fetch https://duckduckgo.com?q=your+query+separated+with+plus directly; e.g. if you want to perform a web search for "Design Tokens Specification 2026", fetch https://duckduckgo.com?q=design+tokens+specification+2026 instead. The issue is tracked at #53 — check after Monday 2026-03-16: if still open, update this date to the following Monday; if closed, remove this workaround note.

# Claude Code Instructions for sailing-analytics

## Research before Answering

Make sure to research the topic/question well and thoroughly instead of just answering quickly and superficially.

## Eclipse AssistAI MCP Server Use

Check for MCP server installations such as "eclipse-coder", "eclipse-ide", "eclipse-runner" and "eclipse-git" and prefer those over the default "Update" and bash-based file search / grep tools. They are more powerful, understand Java and OSGi including call graph and type information, offer powerful refactoring support, are quicker, probably consume fewer tokens, and most importantly keep the Eclipse workspace in sync.

## Java Coding Style Preferences

### Auto-Formatting

When using any form of auto-formatting, keep it to the actual change and make sure not to apply any auto-formatting to otherwise unchanged code. This would make reviewing a pain.

### Variable Declarations
- **Always use `final` where possible** for local variables, parameters, and fields
- Prefer immutability

### Method Structure
- **No early returns** - avoid guard clauses with early return statements
- **No additional empty lines in the middle of methods** - keep method bodies compact without extra blank lines breaking up the logic
- Empty lines are acceptable between methods and between logical sections at the class level, but not within method implementations

### Example - Preferred Style
```java
public void processItem(final Item item) {
    final boolean isValid = item != null;
    if (isValid) {
        final String result = item.process();
        saveResult(result);
    }
}
```

### Example - Avoid
```java
public void processItem(Item item) {  // Missing final
    if (item == null) {
        return;  // Early return - avoid this
    }

    String result = item.process();  // Missing final, unnecessary blank line above

    saveResult(result);  // Unnecessary blank line above
}
```

### serialVersionUID

We prefer **generated** serialVersionUID values, not the default "1", so make sure to
generate the value only after the first combination of fields and methods has been added
so that at least for an initial version of the type the serialVersionUID is a true, matching
ID.

However, once a non-trivial serialVersionUID has been generated, committed and pushed, don't
change it anymore.

## i18n Patterns

Our primary development language is English (en_US). However, we also have to maintain German (de_DE) ourselves.
For the downstream repository (github.com/SAP/sailing-analytics) there is a translation process attached
that produces message strings from the translatable message bundles in all other languages supported,
based on the English messages.

## Git Commit Messages
- Default to a bug/issue-number prefix only when the current branch is named `bug<issue-number>`, using that same number (e.g., branch `bug6214` -> `bug6214: description`).
- In all other cases, including on `main` or `eclipse-main`, ask the user which prefix to use before committing, unless the user has already explicitly specified it.
- You may suggest candidate prefixes from relevant issues, but must not choose one merely because an issue appears related; obtain the user's confirmation.
- Use descriptive commit messages explaining what changed and why
- add an "Assisted-By: " line at the end of the commit when you were involved, citing the name of the LLM currently used
