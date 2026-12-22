# Personal OS

**An Open Personal AI Operating System**

**An AI operating system for everyone.**

> **Note on the current license**: This document describes the long-term vision. The repository is currently at an early prototype stage and is released as **source-available**: **free for personal / non-commercial use; commercial use requires a written license**. "Open" here refers to the goal of building an open ecosystem. The binding terms are in [`LICENSE`](LICENSE).

---

## 1. What do we want to build?

Today, we have more and more AI models, agents, and intelligent software.

Yet users still have to open different apps, choose models, type instructions, manage tasks, and check execution results themselves.

We believe the personal AI of the future should not be merely a chatbot waiting to be asked questions.

It should become a personal intelligence hub that continuously understands the user, coordinates different AIs, connects across devices, and helps get work done.

That is the goal of Personal OS.

We want to build an open personal AI operating system where users only need to express their goals. The system understands intent, invokes the right models and tools, executes tasks, and reports the results back to the user.

## 2. Core Principles

- Human-centered, not centered on any single AI model.
- Users should not have to manage multiple AIs — the system coordinates them.
- No dependence on any single model, software, or hardware.
- Personal data and memory should remain under the user's control.
- An AI's ability to act must be built on explicit authorization.
- The system should help people achieve their own goals, not decide those goals for them.

## 3. Current Prototype

We have built an initial proof-of-concept using an old Android phone.

Capabilities already implemented:

- Android phone as a personal interaction and sensing terminal.
- A lightweight local language model running on the phone.
- The local model interprets user tasks and generates dispatch instructions.
- Bidirectional communication between phone and computer.
- The phone can dispatch tasks to the computer.
- The computer executes tasks through an OpenClaw Agent.
- The computer returns execution results.
- The phone receives results and speaks them aloud.
- Basic camera-based face recognition and proximity sensing.

The system has completed real-world task tests, including looking up web pages and website information on the computer and reading the analysis results back on the phone.

This is an early experimental prototype, not a mature commercial product.

> Note: This repository (`desk-hub-v1`) contains the code for the initial prototype described above. Setup and testing instructions are in [`README.md`](README.md).

## 4. Where we want to go

**Personal Intelligence**
Build long-term personal memory that understands the user's goals, habits, work, and context.

**AI Orchestration**
Coordinate local models, cloud models, and different agents in one unified layer.

**Cross-device Connectivity**
Let phones, computers, desktop devices, and smart-home devices share one personal AI system.

**Ambient Awareness**
Understand the user's environment, activity state, and whether this is a good moment to interrupt.

**Autonomous Task Execution**
Within the scope of user authorization, continuously execute tasks, check results, handle exceptions, and report back.

**Open Ecosystem**
Allow developers to plug in different models, software, devices, and services, and build an open ecosystem together.

## 5. Technical Architecture Direction

Personal OS is planned as a modular architecture:

1. Sensing and interaction terminal
2. Local intent-understanding model
3. Personal memory system
4. Task scheduling and state management
5. Multi-model and agent orchestration layer
6. Cross-device communication layer
7. Software and device execution layer
8. User authorization and security management layer

Concrete technical choices will evolve as the prototype is validated and the community contributes.

## 6. Why "Open"?

We believe a personal AI operating system should not be completely controlled by any one model company, software company, or hardware vendor.

Everyone should own their own personal AI hub.

We hope that by opening it up, more developers, product designers, and AI enthusiasts will join in building it.

We do not expect one person to complete the whole project.

We want to build an open, extensible technical ecosystem that keeps evolving.

## 7. Who we are looking for

- Android developers
- AI model and Agent developers
- Python and backend engineers
- System architects
- UI/UX designers
- Smart hardware developers
- Researchers and enthusiasts interested in Personal AI

Whether you are a professional developer or simply an explorer drawn to this direction, you are welcome to participate.

> How to join: For personal use, modification, and research, see Section 2 of [`LICENSE`](LICENSE) — no application needed. For commercial collaboration and licensing, use the contact below.

## 8. Project Status

**Early Prototype / Active Development**

Local on-phone understanding, cross-device task dispatch, computer-side agent execution, and result return have been validated.

Long-term personal memory, a general permission system, sophisticated attention awareness, and full cross-platform support are still planned or under development.

We are moving from a working prototype toward a real personal AI operating system.

Let's build it together.

---

## Licensing & Contact

- **Personal use / research / modification**: Free, no application required. See Section 2 of [`LICENSE`](LICENSE).
- **Commercial use / licensing / partnership**: A written license is required. [Email suzhe576@gmail.com](mailto:suzhe576@gmail.com?subject=Personal%20OS%20Commercial%20License%20Inquiry) with your organization, use case, scale, and expected duration.
- **Feedback / rights inquiries**: Same email address.

[中文版愿景 / Chinese version](VISION.md)
