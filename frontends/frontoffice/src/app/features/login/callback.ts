import {
  Component,
  OnInit,
  inject,
  signal
} from '@angular/core';

import {
  ActivatedRoute,
  Router
} from '@angular/router';

import { AuthService } from '../../core/auth/auth.service';
import { describeLoginError } from '../../core/auth/oidc-utils';

@Component({
  selector: 'app-auth-callback',
  standalone: true,
  template: `
    <main class="callback-container">
      <section class="callback-card">
        <h1>Smart Building</h1>

        @if (isProcessing()) {
          <p role="status">
            Validating your sign-in...
          </p>
        } @else {
          <div role="alert">
            <h2>Sign-in failed</h2>
            <p>{{ errorMessage() }}</p>
          </div>

          <button type="button" (click)="returnToLogin()">
            Back to sign-in
          </button>
        }
      </section>
    </main>
  `,
  styles: [`
    .callback-container {
      display: flex;
      justify-content: center;
      align-items: center;
      min-height: 100vh;
      padding: 1rem;
      background: #0f172a;
      color: #f1f5f9;
      font-family: Arial, sans-serif;
    }

    .callback-card {
      width: 100%;
      max-width: 440px;
      padding: 2rem;
      text-align: center;
      background: #1e293b;
      border: 1px solid #334155;
      border-radius: 12px;
    }

    button {
      margin-top: 1rem;
      padding: 0.75rem 1.25rem;
      border: 0;
      border-radius: 8px;
      background: #3b82f6;
      color: white;
      cursor: pointer;
    }
  `]
})
export class CallbackComponent implements OnInit {

  protected readonly isProcessing = signal(true);
  protected readonly errorMessage = signal('');

  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly auth = inject(AuthService);

  ngOnInit(): void {
    void this.handleCallback();
  }

  private async handleCallback(): Promise<void> {
    const params = this.route.snapshot.queryParamMap;

    const providerError = params.get('error');
    const code = params.get('code');
    const state = params.get('state');

    if (providerError) {
      this.fail(
        'The IAM server refused or interrupted the sign-in.'
      );
      return;
    }

    if (!code || !state) {
      this.fail(
        'The authentication response is incomplete.'
      );
      return;
    }

    try {
      await this.auth.completeLogin(code, state);

      await this.router.navigateByUrl('/dashboard', {
        replaceUrl: true
      });

    } catch (error: unknown) {
      console.error(
        '[OIDC CALLBACK FRONT OFFICE] Authentication failed:',
        error
      );

      this.fail(describeLoginError(error, 'front'));
    }
  }

  private fail(message: string): void {
    this.errorMessage.set(message);
    this.isProcessing.set(false);
  }

  returnToLogin(): void {
    void this.router.navigateByUrl('/login', {
      replaceUrl: true
    });
  }
}
