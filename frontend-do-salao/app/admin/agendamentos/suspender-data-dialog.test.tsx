import { afterEach, beforeEach, describe, expect, it, vi, type MockInstance } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { toast } from "sonner"
import { MENSAGEM_CONFIRMACAO_SUSPENSAO, SuspenderDataDialog } from "./suspender-data-dialog"
import { solicitarSuspensaoData, type ResultadoSuspensao } from "./suspender-data"

vi.mock("sonner", () => ({
  toast: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
}))

vi.mock("./suspender-data", async (importOriginal) => {
  const original = await importOriginal<typeof import("./suspender-data")>()
  return { ...original, solicitarSuspensaoData: vi.fn() }
})

const solicitarMock = vi.mocked(solicitarSuspensaoData)

function renderizar(props: Partial<Parameters<typeof SuspenderDataDialog>[0]> = {}) {
  const onFechar = vi.fn()
  const onSuspensa = vi.fn()
  render(
    <SuspenderDataDialog
      dataSugerida="2026-12-20"
      dataMinima="2026-12-07"
      onFechar={onFechar}
      onSuspensa={onSuspensa}
      {...props}
    />
  )
  return { onFechar, onSuspensa }
}

const campoData = () => screen.getByLabelText(/Data/) as HTMLInputElement
const botaoSuspender = () => screen.getByRole("button", { name: /Suspender data|Suspendendo/ })

let confirmSpy: MockInstance<typeof window.confirm>

beforeEach(() => {
  vi.clearAllMocks()
  confirmSpy = vi.spyOn(window, "confirm").mockReturnValue(true)
})

afterEach(() => {
  confirmSpy.mockRestore()
})

describe("SuspenderDataDialog", () => {
  it("pede confirmação mostrando a data e as consequências, e envia a data exata escolhida", async () => {
    solicitarMock.mockResolvedValue({
      status: "sucesso",
      resposta: { dataSuspensa: "2026-12-31", agendamentosCancelados: 2 },
    })
    const { onSuspensa } = renderizar()

    fireEvent.change(campoData(), { target: { value: "2026-12-31" } })
    await userEvent.click(botaoSuspender())

    const mensagem = confirmSpy.mock.calls[0][0] as string
    expect(mensagem).toContain("31 de dezembro de 2026")
    expect(mensagem).toContain(MENSAGEM_CONFIRMACAO_SUSPENSAO)
    expect(solicitarMock).toHaveBeenCalledWith("2026-12-31")
    await waitFor(() => expect(onSuspensa).toHaveBeenCalledWith("2026-12-31", expect.anything()))
    expect(toast.success).toHaveBeenCalled()
  })

  it("não envia nada se o administrador desistir na confirmação", async () => {
    confirmSpy.mockReturnValue(false)
    renderizar()

    await userEvent.click(botaoSuspender())

    expect(solicitarMock).not.toHaveBeenCalled()
  })

  it("desabilita o envio quando nenhuma data está selecionada", () => {
    renderizar()

    fireEvent.change(campoData(), { target: { value: "" } })

    expect(botaoSuspender()).toBeDisabled()
  })

  it("impede envios duplicados enquanto a requisição está em andamento", async () => {
    let concluir!: (r: ResultadoSuspensao) => void
    solicitarMock.mockReturnValue(new Promise((r) => (concluir = r)))
    renderizar()

    const form = botaoSuspender().closest("form")!
    fireEvent.submit(form)
    fireEvent.submit(form)
    fireEvent.submit(form)

    await waitFor(() => expect(botaoSuspender()).toBeDisabled())
    expect(botaoSuspender()).toHaveTextContent("Suspendendo...")
    expect(solicitarMock).toHaveBeenCalledTimes(1)

    concluir({ status: "sucesso", resposta: null })
    await waitFor(() => expect(toast.success).toHaveBeenCalled())
  })

  it("exibe aviso (não erro) quando a data já está suspensa e mantém o modal aberto", async () => {
    solicitarMock.mockResolvedValue({ status: "ja-suspensa", mensagem: "Esta data já está suspensa." })
    const { onSuspensa } = renderizar()

    await userEvent.click(botaoSuspender())

    await waitFor(() => expect(toast.warning).toHaveBeenCalledWith("Esta data já está suspensa.", expect.anything()))
    expect(toast.error).not.toHaveBeenCalled()
    expect(onSuspensa).not.toHaveBeenCalled()
  })

  it("em falha de comunicação mostra erro amigável e nunca sucesso", async () => {
    solicitarMock.mockResolvedValue({ status: "erro", mensagem: "Não foi possível suspender a data." })
    const { onSuspensa } = renderizar()

    await userEvent.click(botaoSuspender())

    await waitFor(() => expect(toast.error).toHaveBeenCalledWith("Não foi possível suspender a data."))
    expect(toast.success).not.toHaveBeenCalled()
    expect(onSuspensa).not.toHaveBeenCalled()
    expect(botaoSuspender()).not.toBeDisabled()
  })

  it("sugere hoje quando a data em exibição já passou", () => {
    renderizar({ dataSugerida: "2026-11-01" })

    expect(campoData().value).toBe("2026-12-07")
    expect(campoData().min).toBe("2026-12-07")
  })
})
