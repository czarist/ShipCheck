<p align="center"><img src="logos/logo-principal.svg" alt="ShipCheck" width="128"></p>

<h1 align="center">ShipCheck</h1>

<h3 align="center">Confira suas builds antes de lançar. Uma ferramenta de QA desktop, gratuita e local, que encontra assets faltando, referências quebradas e problemas de input em builds de jogos indie, de qualquer engine.</h3>

<p align="center">
  <a href="README.md">English</a> · <a href="README.pt-BR.md">Português (Brasil)</a>
</p>

<p align="center">
  <img alt="Java 27.0.1.1" src="https://img.shields.io/badge/Java-27.0.1.1-ED8B00?style=flat-square&logo=openjdk&logoColor=white">
  <img alt="Maven" src="https://img.shields.io/badge/build-Maven-C71A36?style=flat-square&logo=apachemaven&logoColor=white">
  <img alt="Quarkus" src="https://img.shields.io/badge/Quarkus-4.0.2-4695EB?style=flat-square&logo=quarkus&logoColor=white">
  <img alt="Angular" src="https://img.shields.io/badge/Angular-22.3.3-DD0031?style=flat-square&logo=angular&logoColor=white">
  <img alt="Electron" src="https://img.shields.io/badge/Electron-45.7.0-47848F?style=flat-square&logo=electron&logoColor=white">
  <img alt="PostgreSQL" src="https://img.shields.io/badge/PostgreSQL-19%20embutido-4169E1?style=flat-square&logo=postgresql&logoColor=white">
  <img alt="Tailwind CSS" src="https://img.shields.io/badge/Tailwind%20CSS-4.3.5-06B6D4?style=flat-square&logo=tailwindcss&logoColor=white">
  <img alt="Font Awesome Free" src="https://img.shields.io/badge/Font%20Awesome-Free-538DD7?style=flat-square&logo=fontawesome&logoColor=white">
  <img alt="AOS" src="https://img.shields.io/badge/AOS-animations-1E88E5?style=flat-square">
  <img alt="Docker" src="https://img.shields.io/badge/dev-Docker-2496ED?style=flat-square&logo=docker&logoColor=white">
  <img alt="Plataformas: Windows e Linux" src="https://img.shields.io/badge/plataformas-Windows%20%7C%20Linux-555555?style=flat-square">
  <img alt="Idiomas: inglês e português" src="https://img.shields.io/badge/i18n-en%20%7C%20pt--BR-6E40C9?style=flat-square">
  <img alt="Versão 0.2.0.1" src="https://img.shields.io/badge/vers%C3%A3o-0.2.0.1-8957E5?style=flat-square">
  <img alt="Status: planejamento" src="https://img.shields.io/badge/status-planejamento-orange?style=flat-square">
  <img alt="Licença: MIT" src="https://img.shields.io/badge/licen%C3%A7a-MIT-blue?style=flat-square&logo=opensourceinitiative&logoColor=white">
</p>

<p align="center">
  <a href="#funcionalidades">Funcionalidades</a> ·
  <a href="#stack">Stack</a> ·
  <a href="#início-rápido">Início rápido</a> ·
  <a href="#configurar-a-ia">Configurar a IA</a> ·
  <a href="#como-funciona">Como funciona</a> ·
  <a href="#desenvolvimento">Desenvolvimento</a> ·
  <a href="ROADMAP.md">Roadmap</a> ·
  <a href="CHANGELOG.md">Changelog</a>
</p>

> **Status: planejamento.** Ainda não há código executável. Este README descreve o que o MVP foi desenhado para fazer; o `ROADMAP.md` mostra o que já está pronto.

## Funcionalidades

### Integridade da build

- **Aponte para uma build e receba a lista do que está errado.** Abra uma pasta de build ou um zip e o ShipCheck compara o que foi empacotado com o que o projeto espera: assets faltando, referências quebradas, arquivos que não deveriam ir junto.
- **Determinístico primeiro.** Cada achado vem de uma regra que você pode ler e testar, então a mesma build sempre dá o mesmo resultado.
- **Nunca executa a sua build.** A análise só lê arquivos. Arquivos compactados são extraídos com segurança (sem path traversal, com limites de tamanho e profundidade) para uma pasta temporária apagada no fim.

### Input / sequências

- **Zonas mortas e curvas de resposta.** Carregue sequências de input gravadas ou perfis de controle e veja onde um eixo para de responder, onde os eixos discordam e quanta resposta se perde.
- **Sequências por trás de bugs intermitentes.** Guarde a sequência e o tempo exatos que dispararam um bug, numa linha do tempo que dá para percorrer passo a passo.

### Qualquer engine

As engines entram por adaptadores atrás de uma única interface de módulos. Nenhuma engine é obrigatória: uma pasta, um zip ou um log exportado bastam. Novos módulos (orçamento de desempenho, sons sem alternativa visual, contraste de interface, estresse de layout, estabilidade em sessões longas) estão em [docs/modules.md](docs/modules.md).

### IA opcional, com a sua assinatura

- **Desligada até você ligar.** Todos os módulos funcionam sem IA.
- **Use a sua chave.** Qualquer API de chat completions compatível com OpenAI: você informa a URL base, o modelo e a chave. O ShipCheck não traz chave nem usa proxy.
- **Explica, nunca decide.** A IA escreve um relatório em linguagem simples, no seu idioma; ela não altera resultados, e os comandos sugeridos só são mostrados, nunca executados.

### Idiomas

A interface começa em inglês e português (Brasil) e troca de idioma sem reiniciar. Achados e erros chegam do backend como códigos e são traduzidos no app, então um idioma novo é só um arquivo de tradução a mais. Os relatórios da IA saem no idioma da interface.

### Local e gratuito

Sem conta, sem pagamento, sem telemetria. O backend escuta só em `127.0.0.1`, com um token por sessão, e o banco roda embutido na sua máquina.

## Stack

As versões são fixadas quando cada parte entra: JDK 27.0.1.1 e a última versão estável de todo o resto (veja o [DECISIONS.md](DECISIONS.md)).

| Camada | Tecnologia |
|---|---|
| Shell desktop | Electron, empacotado com electron-builder (Windows NSIS; Linux AppImage e deb) |
| Interface | Angular, Tailwind CSS, Font Awesome Free (`fas fa-*`), animações AOS, i18n `en` + `pt-BR` |
| Backend | Quarkus no JDK 27.0.1.1 (REST, JDBC, RestClient), build com Maven |
| Java no instalador | JRE reduzido com jlink (27) + Quarkus em modo JVM |
| Banco de dados | PostgreSQL: Docker no desenvolvimento, binários embutidos no app instalado |
| IA | Qualquer API de chat completions compatível com OpenAI (opcional, chave do próprio usuário) |
| Testes | JUnit 5, REST Assured, JaCoCo; testes unitários do Angular e do Electron; Playwright para o end-to-end do Electron e acessibilidade (axe) |
| Desenvolvimento | Só Docker e Docker Compose; GitHub Actions para o CI |

## Início rápido

### Usar o app

Os instaladores para Windows (NSIS) e Linux (AppImage, deb) são gerados no Docker por `make -C desktop package` e, a partir de uma tag `v<versão>`, pelo workflow de release como um rascunho de release; eles são publicados na [página de releases](https://github.com/czarist/ShipCheck/releases), com checksums SHA-256 (primeira release publicada: 0.2.0.1). São gratuitos e sem assinatura digital, então o Windows pode mostrar um aviso do SmartScreen; não há atualização automática, baixe as novas versões manualmente.

### Rodar pelo código-fonte (planejado)

Requisitos: Docker, Docker Compose, git e GNU make 4.2 ou superior. Nada mais é instalado na sua máquina.

```sh
make env     # uma vez: um .env local com um token de sessão gerado (nunca impresso)
make up      # banco, backend e servidor de desenvolvimento do frontend no Docker (FRONTEND=0: só o backend)
make samples   # gera as builds de exemplo (uma vez, antes de `make smoke`)
make smoke   # verificações de HTTP, fluxo do Build Integrity (builds de exemplo), portas publicadas e logs do ambiente em execução
make test    # testes rápidos de todas as partes
make smoke-external EXTERNAL=1   # o app Electron real contra o ambiente (depois de `make up EXTERNAL=1`, `make frontend-build`, `make desktop-image`)
make down    # remove os contêineres do banco, do backend e do servidor de desenvolvimento (não durante `make test-backend`)
```

O ambiente integrado (`make env`, `make up`, `make smoke`, `make down`) é a tarefa X2 e está descrito em `infra/README.md`, junto com a execução do Electron sem tela contra ele (`make smoke-external`); a primeira execução do seu workflow no GitHub ainda não aconteceu.

## Configurar a IA

No app, abra **Configurações → IA** e preencha:

| Campo | Exemplo |
|---|---|
| URL base | `https://api.openai.com/v1`, ou para o GLM da Z.ai `https://api.z.ai/api/paas/v4` |
| Modelo | um nome de modelo aceito pelo seu provedor |
| Chave da API | a sua própria chave, guardada só na sua máquina, cifrada com o cofre do sistema quando disponível |

Só os achados e trechos curtos são enviados, nunca arquivos inteiros, e você vê o que será enviado. A chave nunca vai para logs nem exportações.

## Como funciona

```text
Electron (main) ── escolhe uma porta livre + token da sessão ──▶ backend Quarkus (127.0.0.1) ──▶ PostgreSQL embutido
     │                                                               │
     └─ janela: interface Angular ── REST + token ───────────────────┤
                                                                     ├─ entrada: pasta / zip (extração segura)
                                                                     ├─ módulos: Integridade da build, Input / sequências (adaptadores por engine)
                                                                     │     └─ regras determinísticas → achados (código + parâmetros)
                                                                     └─ AiAnalysisService ──▶ sua API compatível com OpenAI (opcional)
```

- O renderer é isolado (`contextIsolation`, `sandbox`, sem integração com Node, CSP restrita) e só carrega arquivos locais.
- Os achados são guardados com código e parâmetros; a interface os transforma em texto no idioma escolhido.

## Desenvolvimento

O projeto é construído por agentes de código coordenados em ondas, com uma pessoa aprovando cada onda. As regras estão no [AGENTS.md](AGENTS.md); as decisões, no [DECISIONS.md](DECISIONS.md); o programa de testes, com piso de 80% de cobertura de linhas, métodos e classes, em [docs/testing.md](docs/testing.md). Para contribuir, leia o [CONTRIBUTING.md](CONTRIBUTING.md). Para relatar uma vulnerabilidade, veja o [SECURITY.md](SECURITY.md).

## Estrutura do projeto

```text
backend/    Quarkus: API REST, entrada, módulos de análise, cliente de IA, migrações
frontend/   Angular: telas, arquivos de tradução, tema Tailwind
desktop/    Electron: shell, ciclo de vida do backend e do banco, empacotamento
infra/      Docker Compose, alvos do Makefile, workflows de CI, builds de exemplo
docs/       especificação, contratos (API, interface de módulos, formatos, i18n), testes
logos/      arquivos da marca
```

## Licença

[MIT](LICENSE) © 2026 TRENTIN SOLUCOES EM SOFTWARE LTDA - ME.
