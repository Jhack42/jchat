"use client";

import {
  CheckCircle2,
  Clock3,
  LoaderCircle,
  ShieldCheck,
  Trash2,
  Unlink,
  Users,
} from "lucide-react";
import { sileo } from "sileo";
import { useEffect, useState } from "react";

type RegisteredUser = {
  id: number;
  nombre: string;
  correo: string;
  correoVerificado: boolean;
  esAdministrador: boolean;
  puedeBorrar: boolean;
  puedeCambiarRol: boolean;
  identityId: string | null;
  identityRef: string | null;
  identityStatus: string | null;
  deviceCount: number;
  activeDeviceCount: number;
  recoveryKeyConfigured: boolean;
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function isUsersResponse(value: unknown): value is { users: RegisteredUser[] } {
  return (
    isRecord(value) &&
    Array.isArray(value.users) &&
    value.users.every(
      (user) =>
        isRecord(user) &&
        typeof user.id === "number" &&
        Number.isSafeInteger(user.id) &&
        user.id > 0 &&
        typeof user.nombre === "string" &&
        typeof user.correo === "string" &&
        typeof user.correoVerificado === "boolean" &&
        typeof user.esAdministrador === "boolean" &&
        typeof user.puedeBorrar === "boolean" &&
        typeof user.puedeCambiarRol === "boolean" &&
        (user.identityId === null || typeof user.identityId === "string") &&
        (user.identityRef === null || typeof user.identityRef === "string") &&
        (user.identityStatus === null || typeof user.identityStatus === "string") &&
        typeof user.deviceCount === "number" &&
        Number.isSafeInteger(user.deviceCount) &&
        user.deviceCount >= 0 &&
        typeof user.activeDeviceCount === "number" &&
        Number.isSafeInteger(user.activeDeviceCount) &&
        user.activeDeviceCount >= 0 &&
        typeof user.recoveryKeyConfigured === "boolean",
    )
  );
}

function responseMessage(value: unknown, fallback: string) {
  return isRecord(value) && typeof value.message === "string"
    ? value.message
    : fallback;
}

async function readJson(response: Response): Promise<unknown> {
  try {
    return await response.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      const contentType = response.headers.get("content-type") ?? "desconocido";
      throw new Error(
        `El servidor devolvió una respuesta no válida (HTTP ${response.status}; ${contentType}).`,
      );
    }
    throw error;
  }
}

export function RegisteredUsers() {
  const [users, setUsers] = useState<RegisteredUser[]>([]);
  const [isLoading, setIsLoading] = useState(true);
  const [deletingId, setDeletingId] = useState<number | null>(null);
  const [deletingIdentityId, setDeletingIdentityId] = useState<number | null>(null);
  const [changingRoleId, setChangingRoleId] = useState<number | null>(null);
  const [errorMessage, setErrorMessage] = useState("");

  useEffect(() => {
    let active = true;

    async function loadUsers() {
      try {
        const response = await fetch("/api/admin/users", {
          cache: "no-store",
          signal: AbortSignal.timeout(15_000),
        });
        const result: unknown = await readJson(response);
        if (!response.ok || !isUsersResponse(result)) {
          throw new Error(
            responseMessage(result, "No se pudo cargar la lista de usuarios."),
          );
        }
        if (active) {
          setUsers(result.users);
        }
      } catch (error) {
        if (active) {
          setErrorMessage(
            error instanceof Error
              ? error.message
              : "No se pudo cargar la lista de usuarios.",
          );
        }
      } finally {
        if (active) {
          setIsLoading(false);
        }
      }
    }

    void loadUsers();
    return () => {
      active = false;
    };
  }, []);

  async function handleDelete(user: RegisteredUser) {
    if (
      !user.puedeBorrar ||
      deletingId !== null ||
      deletingIdentityId !== null ||
      changingRoleId !== null
    ) return;
    if (!window.confirm(`¿Seguro que deseas borrar a ${user.nombre} (${user.correo})?`)) {
      return;
    }

    setDeletingId(user.id);
    setErrorMessage("");
    try {
      const response = await fetch(`/api/admin/users/${user.id}`, {
        method: "DELETE",
        signal: AbortSignal.timeout(15_000),
      });
      const result: unknown = await readJson(response);
      if (!response.ok || !isRecord(result) || result.success !== true) {
        throw new Error(responseMessage(result, "No se pudo borrar el usuario."));
      }

      setUsers((current) => current.filter((item) => item.id !== user.id));
      sileo.success({ title: "Usuario borrado" });
    } catch (error) {
      const message =
        error instanceof Error ? error.message : "No se pudo borrar el usuario.";
      setErrorMessage(message);
      sileo.error({ title: "Error al borrar usuario", description: message });
    } finally {
      setDeletingId(null);
    }
  }

  async function handleIdentityDelete(user: RegisteredUser) {
    if (
      !user.identityRef ||
      deletingIdentityId !== null ||
      deletingId !== null ||
      changingRoleId !== null
    ) return;
    if (
      !window.confirm(
        `¿Eliminar la identidad de ${user.nombre}? Esta acción elimina sus dispositivos y la Recovery Key registrada. La cuenta continuará activa.`,
      )
    ) {
      return;
    }

    setDeletingIdentityId(user.id);
    setErrorMessage("");
    try {
      const response = await fetch(`/api/admin/users/${user.id}/identity`, {
        method: "DELETE",
        signal: AbortSignal.timeout(15_000),
      });
      const result: unknown = await readJson(response);
      if (
        !response.ok ||
        !isRecord(result) ||
        result.success !== true ||
        !isUsersResponse(result)
      ) {
        throw new Error(responseMessage(result, "No se pudo eliminar la identidad."));
      }

      setUsers(result.users);
      sileo.success({ title: "Identidad eliminada" });
    } catch (error) {
      const message =
        error instanceof Error ? error.message : "No se pudo eliminar la identidad.";
      setErrorMessage(message);
      sileo.error({ title: "Error al eliminar identidad", description: message });
    } finally {
      setDeletingIdentityId(null);
    }
  }

  async function handleRoleChange(user: RegisteredUser) {
    if (
      !user.puedeCambiarRol ||
      changingRoleId !== null ||
      deletingId !== null ||
      deletingIdentityId !== null
    ) return;
    const targetRole = user.esAdministrador ? "ROLE_USER" : "ROLE_ADMIN";
    const targetLabel = user.esAdministrador ? "Usuario" : "Administrador";
    const confirmation = `¿Cambiar el rol de ${user.nombre} a ${targetLabel}?`;
    if (!window.confirm(confirmation)) {
      return;
    }

    setChangingRoleId(user.id);
    setErrorMessage("");
    try {
      const response = await fetch(`/api/admin/users/${user.id}/role`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ role: targetRole }),
        signal: AbortSignal.timeout(15_000),
      });
      const result: unknown = await readJson(response);
      if (
        !response.ok ||
        !isRecord(result) ||
        result.success !== true ||
        !isUsersResponse(result)
      ) {
        throw new Error(responseMessage(result, "No se pudo cambiar el rol del usuario."));
      }

      setUsers(result.users);
      sileo.success({
        title: `Rol cambiado a ${targetLabel.toLowerCase()}`,
      });
    } catch (error) {
      const message =
        error instanceof Error
          ? error.message
          : "No se pudo cambiar el rol del usuario.";
      setErrorMessage(message);
      sileo.error({ title: "Error al cambiar el rol", description: message });
    } finally {
      setChangingRoleId(null);
    }
  }

  return (
    <div className="p-4 sm:p-7 lg:p-10">
      <section className="mx-auto max-w-5xl rounded-3xl border border-slate-200/80 bg-white p-6 shadow-sm dark:border-[#26343b] dark:bg-[#111b21] sm:p-9">
        <div className="flex size-12 items-center justify-center rounded-2xl bg-indigo-50 text-indigo-600 dark:bg-indigo-950/50 dark:text-indigo-300">
          <Users aria-hidden="true" className="size-6" />
        </div>
        <h1 className="mt-6 text-2xl font-semibold tracking-tight text-slate-950 dark:text-[#e9edef]">
          Usuarios registrados
        </h1>

        {errorMessage && (
          <p
            className="mt-6 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-700 dark:border-rose-900/70 dark:bg-rose-950/40 dark:text-rose-300"
            role="alert"
          >
            {errorMessage}
          </p>
        )}

        {isLoading ? (
          <div
            className="mt-8 flex items-center gap-3 text-sm text-slate-500 dark:text-[#aebac1]"
            role="status"
          >
            <LoaderCircle aria-hidden="true" className="size-5 animate-spin" />
            Cargando usuarios…
          </div>
        ) : users.length === 0 && !errorMessage ? (
          <p className="mt-8 text-sm text-slate-500 dark:text-[#aebac1]">
            No hay usuarios registrados.
          </p>
        ) : users.length > 0 ? (
          <div className="mt-8 overflow-x-auto rounded-2xl border border-slate-200 dark:border-[#374248]">
            <table className="w-full min-w-[72rem] divide-y divide-slate-200 text-left dark:divide-[#374248]">
              <thead className="bg-slate-50 dark:bg-[#202c33]">
                <tr>
                  <th
                    className="px-5 py-3 text-xs font-semibold uppercase tracking-wide text-slate-500 dark:text-[#aebac1]"
                    scope="col"
                  >
                    Nombre
                  </th>
                  <th
                    className="px-5 py-3 text-xs font-semibold uppercase tracking-wide text-slate-500 dark:text-[#aebac1]"
                    scope="col"
                  >
                    Correo
                  </th>
                  <th
                    className="px-5 py-3 text-xs font-semibold uppercase tracking-wide text-slate-500 dark:text-[#aebac1]"
                    scope="col"
                  >
                    Rol
                  </th>
                  <th
                    className="px-5 py-3 text-xs font-semibold uppercase tracking-wide text-slate-500 dark:text-[#aebac1]"
                    scope="col"
                  >
                    Verificación
                  </th>
                  <th
                    className="px-5 py-3 text-xs font-semibold uppercase tracking-wide text-slate-500 dark:text-[#aebac1]"
                    scope="col"
                  >
                    Identidad
                  </th>
                  <th
                    className="px-5 py-3 text-right text-xs font-semibold uppercase tracking-wide text-slate-500 dark:text-[#aebac1]"
                    scope="col"
                  >
                    Acciones
                  </th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100 dark:divide-[#26343b]">
                {users.map((user) => (
                  <tr className="bg-white dark:bg-[#111b21]" key={user.id}>
                    <td className="px-5 py-4 text-sm font-medium text-slate-900 dark:text-[#e9edef]">
                      {user.nombre}
                    </td>
                    <td className="px-5 py-4 text-sm text-slate-600 dark:text-[#aebac1]">
                      {user.correo}
                    </td>
                    <td className="px-5 py-4">
                      <span
                        className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-semibold ${
                          user.esAdministrador
                            ? "bg-indigo-50 text-indigo-700 dark:bg-indigo-950/50 dark:text-indigo-300"
                            : "bg-slate-100 text-slate-700 dark:bg-[#202c33] dark:text-[#d1d7db]"
                        }`}
                      >
                        {user.esAdministrador && (
                          <ShieldCheck aria-hidden="true" className="size-3.5" />
                        )}
                        {user.esAdministrador ? "Administrador" : "Usuario"}
                      </span>
                    </td>
                    <td className="px-5 py-4">
                      <span
                        className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-semibold ${
                          user.correoVerificado
                            ? "bg-emerald-50 text-emerald-700 dark:bg-emerald-950/40 dark:text-emerald-300"
                            : "bg-amber-50 text-amber-700 dark:bg-amber-950/40 dark:text-amber-300"
                        }`}
                      >
                        {user.correoVerificado ? (
                          <CheckCircle2 aria-hidden="true" className="size-3.5" />
                        ) : (
                          <Clock3 aria-hidden="true" className="size-3.5" />
                        )}
                        {user.correoVerificado ? "Verificado" : "Pendiente"}
                      </span>
                    </td>
                    <td className="max-w-96 px-5 py-4">
                      {user.identityRef ? (
                        <div>
                          <p
                            className="truncate font-mono text-xs text-slate-700 dark:text-[#d1d7db]"
                            title={user.identityRef}
                          >
                            {user.identityRef}
                          </p>
                          {user.identityId && (
                            <p
                              className="mt-1 truncate font-mono text-[0.7rem] text-slate-400 dark:text-[#8696a0]"
                              title={user.identityId}
                            >
                              ID local: {user.identityId}
                            </p>
                          )}
                          <p className="mt-1 text-xs text-slate-500 dark:text-[#aebac1]">
                            {user.identityStatus === "ACTIVE"
                              ? "Vinculada"
                              : user.identityStatus ?? "Estado desconocido"}
                            {" · "}
                            {user.activeDeviceCount} autorizado
                            {user.activeDeviceCount === 1 ? "" : "s"} de {user.deviceCount}
                          </p>
                          {user.recoveryKeyConfigured && (
                            <p className="mt-1 text-xs font-medium text-emerald-700 dark:text-emerald-300">
                              Recuperación registrada
                            </p>
                          )}
                        </div>
                      ) : (
                        <span className="inline-flex rounded-full bg-slate-100 px-2.5 py-1 text-xs font-semibold text-slate-600 dark:bg-[#202c33] dark:text-[#aebac1]">
                          Sin identidad
                        </span>
                      )}
                    </td>
                    <td className="px-5 py-4">
                      <div className="flex justify-end gap-2">
                        {user.identityRef && (
                          <button
                            aria-label={`Eliminar identidad de ${user.nombre}`}
                            className="inline-flex items-center gap-2 rounded-lg border border-rose-200 px-3 py-2 text-sm font-semibold text-rose-700 transition hover:bg-rose-50 disabled:cursor-not-allowed disabled:opacity-50 dark:border-rose-900/70 dark:text-rose-300 dark:hover:bg-rose-950/40"
                            disabled={
                              deletingIdentityId !== null ||
                              deletingId !== null ||
                              changingRoleId !== null
                            }
                            onClick={() => void handleIdentityDelete(user)}
                            title="Eliminar identidad, dispositivos y Recovery Key"
                            type="button"
                          >
                            {deletingIdentityId === user.id ? (
                              <LoaderCircle
                                aria-hidden="true"
                                className="size-4 animate-spin"
                              />
                            ) : (
                              <Unlink aria-hidden="true" className="size-4" />
                            )}
                            Eliminar identidad
                          </button>
                        )}
                        {user.puedeCambiarRol && (
                          <button
                            aria-label={
                              user.esAdministrador
                                ? `Cambiar a usuario a ${user.nombre}`
                                : `Hacer administrador a ${user.nombre}`
                            }
                            className={`inline-flex items-center gap-2 rounded-lg border px-3 py-2 text-sm font-semibold transition disabled:cursor-not-allowed disabled:opacity-50 ${
                              user.esAdministrador
                                ? "border-slate-200 text-slate-700 hover:bg-slate-50 dark:border-[#374248] dark:text-[#d1d7db] dark:hover:bg-[#202c33]"
                                : "border-indigo-200 text-indigo-700 hover:bg-indigo-50 dark:border-indigo-900/70 dark:text-indigo-300 dark:hover:bg-indigo-950/40"
                            }`}
                            disabled={
                              changingRoleId !== null ||
                              deletingId !== null ||
                              deletingIdentityId !== null
                            }
                            onClick={() => void handleRoleChange(user)}
                            type="button"
                          >
                            {changingRoleId === user.id ? (
                              <LoaderCircle
                                aria-hidden="true"
                                className="size-4 animate-spin"
                              />
                            ) : (
                              <ShieldCheck aria-hidden="true" className="size-4" />
                            )}
                            {user.esAdministrador ? "Cambiar a usuario" : "Hacer admin"}
                          </button>
                        )}
                        <button
                          aria-label={`Borrar usuario ${user.nombre}`}
                          className="inline-flex items-center gap-2 rounded-lg border border-rose-200 px-3 py-2 text-sm font-semibold text-rose-700 transition hover:bg-rose-50 disabled:cursor-not-allowed disabled:opacity-50 dark:border-rose-900/70 dark:text-rose-300 dark:hover:bg-rose-950/40"
                          disabled={
                            !user.puedeBorrar ||
                            deletingId !== null ||
                            deletingIdentityId !== null ||
                            changingRoleId !== null
                          }
                          onClick={() => void handleDelete(user)}
                          title={
                            user.puedeBorrar
                              ? "Borrar usuario"
                              : "No puedes borrar tu cuenta ni al único administrador."
                          }
                          type="button"
                        >
                          {deletingId === user.id ? (
                            <LoaderCircle
                              aria-hidden="true"
                              className="size-4 animate-spin"
                            />
                          ) : (
                            <Trash2 aria-hidden="true" className="size-4" />
                          )}
                          Borrar
                        </button>
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : null}
      </section>
    </div>
  );
}
