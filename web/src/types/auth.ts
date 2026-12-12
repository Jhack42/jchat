export type AuthenticatedUser = {
  nombreUsuario: string;
  correo: string;
  nombre?: string | null;
  apellido?: string | null;
  picture?: string | null;
  roles: string[];
};
