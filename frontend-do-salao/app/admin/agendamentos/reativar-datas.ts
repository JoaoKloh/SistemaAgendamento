import useSWR from "swr"
import { apiFetch } from "@/lib/api-client"
import { ehDataISOValida, lerMensagemBackend, MENSAGEM_ERRO_GENERICO, type DataISO } from "./suspender-data"

export const URL_DATAS_SUSPENSAS = "/api/admin/datas-suspensas"

// Item de GET /admin/datas-suspensas (espelha DataSuspensaItemResponseDTO.java)
export interface DataSuspensaItemResponseDTO {
  dataSuspensa: DataISO
}

export type ResultadoReativacaoData =
  | { data: DataISO; status: "reativada" }
  /** 404: a data já não estava suspensa (ex.: reativada em outra aba). */
  | { data: DataISO; status: "nao-suspensa" }
  | { data: DataISO; status: "erro"; mensagem: string }

export interface ResumoReativacao {
  reativadas: DataISO[]
  naoSuspensas: DataISO[]
  falhas: { data: DataISO; mensagem: string }[]
}

export const MENSAGEM_ERRO_LISTAGEM = "Não foi possível carregar as datas suspensas."
const MENSAGEM_SESSAO_EXPIRADA = "Sua sessão expirou. Faça login novamente."
const MENSAGEM_SEM_PERMISSAO = "Você não tem permissão para reativar datas."
const MENSAGEM_MUITAS_REQUISICOES = "Muitas solicitações em sequência. Aguarde alguns instantes e tente novamente."

/**
 * Mantém só as datas de hoje em diante, sem repetição e em ordem. O backend
 * já filtra pelo fuso de São Paulo; repetimos a regra aqui para a lista
 * nunca mostrar dia passado (ex.: modal aberto atravessando a meia-noite).
 * A comparação é feita entre strings `YYYY-MM-DD`, que ordenam como datas
 * sem passar por `Date` — portanto sem deslocamento de fuso.
 */
export function filtrarDatasAPartirDe(itens: DataSuspensaItemResponseDTO[], hoje: DataISO): DataISO[] {
  const datas = itens.map((item) => item.dataSuspensa).filter((data) => ehDataISOValida(data) && data >= hoje)
  return Array.from(new Set(datas)).sort()
}

const fetcherDatasSuspensas = (url: string): Promise<DataSuspensaItemResponseDTO[]> =>
  apiFetch(url).then((res) => {
    if (res.status === 401) throw new Error(MENSAGEM_SESSAO_EXPIRADA)
    if (res.status === 403) throw new Error(MENSAGEM_SEM_PERMISSAO)
    if (!res.ok) throw new Error(MENSAGEM_ERRO_LISTAGEM)
    return res.json()
  })

/**
 * GET /admin/datas-suspensas pelo BFF. Só é chamado enquanto o modal de
 * reativação está montado; `mutate` serve tanto para "Tentar novamente"
 * quanto para atualizar a lista depois de salvar.
 */
export function useDatasSuspensas() {
  const { data, error, isLoading, mutate } = useSWR<DataSuspensaItemResponseDTO[]>(
    URL_DATAS_SUSPENSAS,
    fetcherDatasSuspensas,
    { revalidateOnFocus: false, shouldRetryOnError: false }
  )

  return {
    datasSuspensas: data ?? [],
    isLoadingDatasSuspensas: isLoading,
    errorDatasSuspensas: error as Error | undefined,
    mutateDatasSuspensas: mutate,
  }
}

/** DELETE /admin/datas-suspensas/{data} pelo BFF: reativa uma única data. */
export async function reativarData(data: DataISO): Promise<ResultadoReativacaoData> {
  let res: Response
  try {
    res = await apiFetch(`${URL_DATAS_SUSPENSAS}/${encodeURIComponent(data)}`, {
      method: "DELETE",
      credentials: "include",
    })
  } catch {
    return { data, status: "erro", mensagem: MENSAGEM_ERRO_GENERICO }
  }

  if (res.ok) return { data, status: "reativada" }
  if (res.status === 404 || res.status === 409) return { data, status: "nao-suspensa" }
  if (res.status === 401) return { data, status: "erro", mensagem: MENSAGEM_SESSAO_EXPIRADA }
  if (res.status === 403) return { data, status: "erro", mensagem: MENSAGEM_SEM_PERMISSAO }
  if (res.status === 429) return { data, status: "erro", mensagem: MENSAGEM_MUITAS_REQUISICOES }
  if (res.status === 400) {
    return { data, status: "erro", mensagem: (await lerMensagemBackend(res)) ?? MENSAGEM_ERRO_GENERICO }
  }
  return { data, status: "erro", mensagem: MENSAGEM_ERRO_GENERICO }
}

/**
 * O backend só reativa uma data por chamada. As datas são processadas uma a
 * uma (sem rajada contra o rate limit) e a falha de uma não interrompe as
 * demais; o resumo separa o que foi reativado do que falhou.
 */
export async function reativarDatas(datas: DataISO[]): Promise<ResumoReativacao> {
  const resumo: ResumoReativacao = { reativadas: [], naoSuspensas: [], falhas: [] }

  for (const data of Array.from(new Set(datas))) {
    const resultado = await reativarData(data)
    if (resultado.status === "reativada") resumo.reativadas.push(data)
    else if (resultado.status === "nao-suspensa") resumo.naoSuspensas.push(data)
    else resumo.falhas.push({ data, mensagem: resultado.mensagem })
  }

  return resumo
}
