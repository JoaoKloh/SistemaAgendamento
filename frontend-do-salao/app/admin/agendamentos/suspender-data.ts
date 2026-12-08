import { apiFetch } from "@/lib/api-client"

/** Data de calendário no formato ISO `YYYY-MM-DD`, sem hora nem fuso (LocalDate do Java). */
export type DataISO = string

// Payload de POST /admin/datas-suspensas (espelha DataSuspensaRequestDTO.java)
export interface DataSuspensaRequestDTO {
  data: DataISO
}

// Resposta 201 de POST /admin/datas-suspensas (espelha DataSuspensaResponseDTO.java)
export interface DataSuspensaResponseDTO {
  dataSuspensa: DataISO
  agendamentosCancelados: number
}

export type ResultadoSuspensao =
  | { status: "sucesso"; resposta: DataSuspensaResponseDTO | null }
  | { status: "ja-suspensa"; mensagem: string }
  | { status: "erro"; mensagem: string }

export const MENSAGEM_JA_SUSPENSA = "Esta data já está suspensa."
export const MENSAGEM_ERRO_GENERICO = "Não foi possível suspender a data. Tente novamente em instantes."
const MENSAGEM_SEM_PERMISSAO = "Você não tem permissão para suspender datas."
const MENSAGEM_SESSAO_EXPIRADA = "Sua sessão expirou. Faça login novamente."

const PADRAO_DATA_ISO = /^\d{4}-\d{2}-\d{2}$/

/**
 * Valida a string vinda do <input type="date"> sem convertê-la em Date: o
 * valor já é o dia escolhido em `YYYY-MM-DD`, e passar por `new Date(iso)`
 * (interpretado como UTC) poderia deslocá-lo para o dia anterior no Brasil.
 */
export function ehDataISOValida(valor: string): valor is DataISO {
  if (!PADRAO_DATA_ISO.test(valor)) return false
  const [ano, mes, dia] = valor.split("-").map(Number)
  const data = new Date(ano, mes - 1, dia)
  return data.getFullYear() === ano && data.getMonth() === mes - 1 && data.getDate() === dia
}

/** "segunda-feira, 21 de dezembro de 2026" — montada no fuso local, sem deslocamento de dia. */
export function formatarDataPorExtenso(iso: DataISO): string {
  const [ano, mes, dia] = iso.split("-").map(Number)
  return new Intl.DateTimeFormat("pt-BR", { dateStyle: "full" }).format(new Date(ano, mes - 1, dia))
}

export async function lerMensagemBackend(res: Response): Promise<string | null> {
  const corpo: unknown = await res.json().catch(() => null)
  if (corpo && typeof corpo === "object" && "message" in corpo && typeof corpo.message === "string") {
    return corpo.message
  }
  return null
}

/**
 * Solicita a suspensão de uma data pelo BFF (/api/* → Spring Boot).
 *
 * A renovação de sessão em 401 fica a cargo do apiFetch; aqui só traduzimos
 * o status final em uma mensagem para o administrador. Erros 5xx e de rede
 * nunca expõem o detalhe técnico.
 */
export async function solicitarSuspensaoData(data: DataISO): Promise<ResultadoSuspensao> {
  const payload: DataSuspensaRequestDTO = { data }

  let res: Response
  try {
    res = await apiFetch("/api/admin/datas-suspensas", {
      method: "POST",
      credentials: "include",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload),
    })
  } catch {
    return { status: "erro", mensagem: MENSAGEM_ERRO_GENERICO }
  }

  if (res.ok) {
    const resposta = (await res.json().catch(() => null)) as DataSuspensaResponseDTO | null
    return { status: "sucesso", resposta }
  }

  if (res.status === 409) {
    return { status: "ja-suspensa", mensagem: (await lerMensagemBackend(res)) ?? MENSAGEM_JA_SUSPENSA }
  }
  if (res.status === 401) return { status: "erro", mensagem: MENSAGEM_SESSAO_EXPIRADA }
  if (res.status === 403) return { status: "erro", mensagem: MENSAGEM_SEM_PERMISSAO }
  // 400 vem das validações do DTO (ex.: data no passado), com texto pensado para o usuário.
  if (res.status === 400) {
    return { status: "erro", mensagem: (await lerMensagemBackend(res)) ?? MENSAGEM_ERRO_GENERICO }
  }
  return { status: "erro", mensagem: MENSAGEM_ERRO_GENERICO }
}
