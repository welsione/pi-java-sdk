# Security Policy

## Supported Versions

Security fixes are applied to the latest released minor version.

| Version | Supported          |
| ------- | ------------------ |
| 0.1.x   | :white_check_mark: |

## Reporting a Vulnerability

Please **do not** open a public issue for security vulnerabilities.

Report vulnerabilities privately by email to **765952327@qq.com** with:

- A description of the vulnerability and affected component
- Steps to reproduce or a proof of concept
- Potential impact and any suggested mitigation
- Your contact information for follow-up

You can expect an acknowledgement within 72 hours. Please allow reasonable time
for a fix and coordinated disclosure before publishing details.

## Scope

This project executes user-configured tools (including shell commands) and sends
requests to model providers. Reports about prompt injection inside model output,
provider-side vulnerabilities, or third-party dependencies should be directed to
the relevant upstream project unless they expose a new vulnerability in this SDK.
