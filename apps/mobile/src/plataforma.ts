import AsyncStorage from '@react-native-async-storage/async-storage';
import { randomUUID } from 'expo-crypto';
import * as SecureStore from 'expo-secure-store';
import type { Armazenamento } from './dominio/armazenamento';

// 10.0.2.2 é o host da máquina vista pelo emulador Android. Em aparelho real use o IP da máquina na rede.
export const API_URL = process.env.EXPO_PUBLIC_API_URL ?? 'http://10.0.2.2:8080';

/** Catálogo e fila: armazenamento persistente do aparelho, sempre sob chaves de loja e usuário. */
export const armazenamentoLocal: Armazenamento = {
  obter: (c) => AsyncStorage.getItem(c),
  gravar: (c, v) => AsyncStorage.setItem(c, v),
  remover: (c) => AsyncStorage.removeItem(c),
  chaves: async () => [...(await AsyncStorage.getAllKeys())],
};

/** Token de sessão: cofre seguro do sistema (Keystore no Android, Keychain no iOS). */
export const armazenamentoSeguro: Armazenamento = {
  obter: (c) => SecureStore.getItemAsync(c),
  gravar: (c, v) => SecureStore.setItemAsync(c, v),
  remover: (c) => SecureStore.deleteItemAsync(c),
  // O cofre seguro não lista chaves e guarda só o token da sessão, que o logout já apaga.
  chaves: async () => [],
};

export const novaChaveOperacao = (): string => randomUUID();
