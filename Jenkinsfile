pipeline {
    agent any

    stages {
        stage('Checkout') {
            steps {
                checkout scm
            }
        }
        stage('Backend Test') {
            steps {
                dir('todoapp') {
                    sh './gradlew test'
                }
            }
        }
        stage('Frontend Test') {
            steps {
                dir('todoapp/frontend') {
                    sh 'npm ci && npx vitest run'
                }
            }
        }
        stage('Build Backend Image') {
            steps {
                sh "docker build -f todoapp/Dockerfile.backend -t todoapp-backend:${env.BUILD_NUMBER} ."
            }
        }
        stage('Build Frontend Image') {
            steps {
                sh "docker build -f todoapp/frontend/Dockerfile.frontend -t todoapp-frontend:${env.BUILD_NUMBER} todoapp/frontend/"
            }
        }
    }

    post {
        always {
            junit allowEmptyResults: true, testResults: 'todoapp/build/test-results/**/*.xml'
            cleanWs()
        }
    }
}
