---
inclusion: always
---

# Working Style & Conventions

## Learning-Oriented Project

This is a learning exercise. Code, explanations, and decisions should prioritize clarity and understandability over cleverness or over-engineering.

- Prefer simple, readable solutions over terse or abstract ones
- When multiple approaches exist, briefly explain the tradeoffs so the developer can learn from the choice
- Use comments to explain non-obvious logic, especially around auth, JWT handling, and Spring/Angular integration points
- Avoid introducing patterns or dependencies that aren't already part of the tech stack without flagging them explicitly

## Presentation Readiness

The codebase may be demonstrated or explained in a presentation setting. Keep this in mind when writing or modifying code:

- Keep method and variable names descriptive and self-documenting
- Avoid deeply nested logic — prefer early returns and guard clauses
- Structure changes so they're easy to walk through top-to-bottom

## Token & Credit Efficiency

If a requested task would require a disproportionate number of tokens or credits (e.g., regenerating large files unnecessarily, repeated broad searches, or redundant rewrites), flag this to the developer before proceeding and suggest a more targeted approach.

## Code Consistency

- Follow the existing four-layer architecture strictly: Controller → Service → Repository → Entity
- Match the naming and style of existing classes before introducing new patterns
- Do not add new libraries or dependencies without explicit approval
- Keep frontend and backend concerns cleanly separated — no business logic in Angular components or Spring controllers
