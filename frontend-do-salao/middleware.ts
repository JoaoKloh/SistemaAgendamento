import { NextResponse } from 'next/server'
import type { NextRequest } from 'next/server'
import { decodeJwt } from 'jose'
import { exigeAutenticacao, montarUrlLogin, obterDestinoSeguro, REDIRECT_PARAM } from '@/lib/auth-redirect'
import { renovarSessaoNoServidor, type ResultadoRenovacaoServidor } from '@/lib/auth-refresh'

const BACKEND_URL = process.env.BACKEND_API_URL || 'http://localhost:8080'

// Retorna true apenas para um JWT decodificável e ainda não expirado.
function tokenValido(token: string | undefined): boolean {
  if (!token) return false
  try {
    const payload = decodeJwt(token)
    return !payload.exp || Date.now() < payload.exp * 1000
  } catch (_) {
    return false
  }
}

export async function middleware(request: NextRequest) {
  let token = request.cookies.get('accessToken')?.value

  // 0. Access token ausente/expirado mas refresh token presente: tenta
  // renovar antes de decidir. Com sucesso, o novo token segue tanto para o
  // navegador (Set-Cookie) quanto para o SSR desta mesma requisição.
  let renovacao: ResultadoRenovacaoServidor | null = null
  if (!tokenValido(token) && request.cookies.has('refreshToken')) {
    renovacao = await renovarSessaoNoServidor(
      BACKEND_URL,
      request.headers.get('cookie') ?? '',
      request.headers.get('x-forwarded-for'),
    )
    if (renovacao.status === 'renovado') {
      token = renovacao.accessToken
      request.cookies.set('accessToken', renovacao.accessToken)
    }
    console.log("token renovado")
  }

  const response = decidirRota(request, token, renovacao?.status === 'renovado')

  if (renovacao?.status === 'renovado') {
    for (const cookie of renovacao.setCookies) {
      response.headers.append('set-cookie', cookie)
    }
  } else if (renovacao?.status === 'sessao-expirada') {
    // O backend confirmou que o refresh token não vale mais: remove os
    // cookies para não repetir a tentativa a cada navegação.
    response.cookies.delete('accessToken')
    response.cookies.delete('refreshToken')
    response.cookies.delete('is-authenticated')
  }

  return response
}

function decidirRota(request: NextRequest, token: string | undefined, renovado: boolean): NextResponse {
  const { pathname, search } = request.nextUrl

  const isAdminRoute = pathname.startsWith('/admin')
  const isAuthRoute = pathname.startsWith('/auth')

  // 1. Se já está autenticado com token válido e tenta acessar /auth/login
  if (isAuthRoute && token) {
    try {
      const payload = decodeJwt(token)

      // Checa se o token AINDA NÃO expirou
      if (payload.exp && Date.now() < payload.exp * 1000) {
        const destino = obterDestinoSeguro(request.nextUrl.searchParams.get(REDIRECT_PARAM))
        if (destino) {
          return NextResponse.redirect(new URL(destino, request.url))
        }
        const roles = (payload.roles as string[]) || []
        const isTargetAdmin = roles.includes('ROLE_ADMIN') || roles.includes('ADMIN')
        return NextResponse.redirect(new URL(isTargetAdmin ? '/admin' : '/', request.url))
      }
    } catch (_) {
      // Se o token for inválido/corrompido, permite continuar para carregar a página de login
    }
  }

  // 2. Rotas que exigem login (agendamento): sem token válido, vai para o
  // login levando o destino original em ?redirect= para voltar após autenticar.
  if (exigeAutenticacao(pathname) && !tokenValido(token)) {
    const response = NextResponse.redirect(new URL(montarUrlLogin(pathname + search), request.url))
    if (token) {
      response.cookies.delete('accessToken')
      response.cookies.delete('refreshToken')
      response.cookies.delete('is-authenticated')
    }
    return response
  }

  // 3. Tenta acessar rota de Admin sem nenhum token — antes só o passo abaixo
  // (isAdminRoute && token) existia, então uma visita SEM cookie nenhum caía
  // direto no NextResponse.next() e a casca visual do admin era renderizada
  // mesmo deslogado (o backend barrava só os dados, via Spring Security).
  if (isAdminRoute && !token) {
    return NextResponse.redirect(new URL('/', request.url))
  }

  // 4. Tenta acessar rota de Admin E possui token
  if (isAdminRoute && token) {
    try {
      const payload = decodeJwt(token)

      // Valida se o token EXPIROU
      if (payload.exp && Date.now() >= payload.exp * 1000) {
        const response = NextResponse.redirect(new URL('/auth/login', request.url))
        response.cookies.delete('accessToken')
        response.cookies.delete('refreshToken')
        response.cookies.delete('is-authenticated')
        return response
      }

      const roles = (payload.roles as string[]) || []
      const temAcessoAdmin = roles.includes('ROLE_ADMIN') || roles.includes('ADMIN')

      // Se NÃO for Admin, redireciona para a home
      if (!temAcessoAdmin) {
        return NextResponse.redirect(new URL('/', request.url))
      }
    } catch (error) {
      // Em caso de erro de decode, apaga os cookies e força login
      const response = NextResponse.redirect(new URL('/auth/login', request.url))
      response.cookies.delete('accessToken')
      response.cookies.delete('refreshToken')
      response.cookies.delete('is-authenticated')
      return response
    }
  }

  // Após renovar, repassa o cookie de requisição atualizado para que os
  // Server Components (backendFetch) já usem o novo access token.
  return renovado ? NextResponse.next({ request: { headers: request.headers } }) : NextResponse.next()
}

export const config = {
  matcher: [
    '/admin/:path*',
    '/dashboard/:path*',
    '/auth/:path*',
    '/agendamento/:path*',
    '/meus-agendamentos/:path*',
  ],
}